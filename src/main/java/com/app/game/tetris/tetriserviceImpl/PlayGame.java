package com.app.game.tetris.tetriserviceImpl;

import com.app.game.tetris.gameservice.GameService;
import com.app.game.tetris.model.Game;
import com.app.game.tetris.model.SavedGame;
import com.app.game.tetris.model.Stage;
import com.app.game.tetris.model.State;
import com.app.game.tetris.model.Tetramino;
import com.app.game.tetris.tetriservice.PlayGameService;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.UnaryOperator;

@Service
public class PlayGame implements PlayGameService {
    private static final Logger log = LoggerFactory.getLogger(PlayGame.class);

    // 🔥 ОПТИМИЗАЦИЯ ПАМЯТИ: Статический пул, чтобы не плодить HashMap на каждый спавн фигуры
    private static final Map<Character, Tetramino> TETRAMINO_POOL = new HashMap<>();
    private static final char[] TETRAMINO_KEYS = "IJLOSTZK".toCharArray();

    static {
        TETRAMINO_POOL.put('0', new Tetramino(new char[][]{{'0'}}));
        TETRAMINO_POOL.put('I', new Tetramino(new char[][]{{'0', 'I', '0', '0'}, {'0', 'I', '0', '0'}, {'0', 'I', '0', '0'}, {'0', 'I', '0', '0'}}));
        TETRAMINO_POOL.put('J', new Tetramino(new char[][]{{'0', 'J', '0'}, {'0', 'J', '0'}, {'J', 'J', '0'}}));
        TETRAMINO_POOL.put('L', new Tetramino(new char[][]{{'0', 'L', '0'}, {'0', 'L', '0'}, {'0', 'L', 'L'}}));
        TETRAMINO_POOL.put('O', new Tetramino(new char[][]{{'O', 'O'}, {'O', 'O'}}));
        TETRAMINO_POOL.put('S', new Tetramino(new char[][]{{'0', 'S', 'S'}, {'S', 'S', '0'}, {'0', '0', '0'}}));
        TETRAMINO_POOL.put('T', new Tetramino(new char[][]{{'0', '0', '0'}, {'T', 'T', 'T'}, {'0', 'T', '0'}}));
        TETRAMINO_POOL.put('Z', new Tetramino(new char[][]{{'Z', 'Z', '0'}, {'0', 'Z', 'Z'}, {'0', '0', '0'}}));
        TETRAMINO_POOL.put('K', new Tetramino(new char[][]{{'K', 'K', 'K'}, {'0', 'K', '0'}, {'0', 'K', '0'}}));
    }

    @Value("${width}")
    int WIDTH;
    @Value("${height}")
    int HEIGHT;

    private final IMap<String, State> userStates;

    public PlayGame(HazelcastInstance hazelcastInstance) {
        this.userStates = hazelcastInstance.getMap("user-states");
    }

    // Хранит активный таймер падения фигуры (ScheduledFuture) по ключу userId:
    // позволяет проверять, запущена ли партия (hasUserTask), защищаться от двойного старта
    // и останавливать таймер при Save, Restart, удалении игрока или Game Over.
    // Используется локальная ConcurrentHashMap (а не Hazelcast IMap), так как ScheduledFuture
    // привязан к планировщику текущей JVM и не сериализуется для передачи по сети.
    private final ConcurrentHashMap<String, ScheduledFuture<?>> userTasks = new ConcurrentHashMap<>();

    // Сохраняет ссылку на таймер падения игрока и отменяет предыдущий, если он еще активен
    @Override
    public void setUserTask(String userId, ScheduledFuture<?> task) {
        ScheduledFuture<?> previous = userTasks.put(userId, task);
        if (previous != null && previous != task) {
            previous.cancel(false);
        }
    }

    // Останавливает и удаляет активный таймер автопадения фигур для указанного игрока
    @Override
    public void stopUserTask(String userId) {
        ScheduledFuture<?> task = userTasks.remove(userId);
        if (task != null) {
            boolean cancelled = task.cancel(true);
            if (cancelled) {
                log.info("Loom-таск для пользователя {} успешно остановлен", userId);
            }
        } else {
            log.warn("Попытка остановить таск для {}, но активных задач не найдено", userId);
        }
    }

    @Override
    public void setState(State state, String userId) {
        userStates.put(userId, state);
    }

    @Override
    public State getState(String userId) {
        return userStates.get(userId);
    }

    // Блокирует только ключ конкретного игрока в Hazelcast IMap (не блокируя остальных игроков),
    // исключая гонку между фоновым таймером падения и ручными нажатиями клавиш.
    // Внутри выполняются только микросекундные вычисления в RAM без сети и диска.
    private State updateStateAtomically(String userId, UnaryOperator<State> updater) {
        userStates.lock(userId);
        try {
            State current = userStates.get(userId);
            if (current == null) {
                return null;
            }
            State updated = updater.apply(current);
            if (updated != null) {
                userStates.put(userId, updated);
            }
            return updated;
        } finally {
            userStates.unlock(userId);
        }
    }

    // Атомарно рассчитывает шаг падения фигуры вниз; если спавн следующей фигуры невозможен,
    // останавливает таймер и переводит состояние в isRunning = false (Game Over)
    @Override
    public State createStateAfterMoveDown(State state, GameService gameService, String userId) {
        return updateStateAtomically(userId, freshState -> {
            Optional<State> moveDownState = moveDown(freshState, getStepDown(freshState));
            if (moveDownState.isEmpty()) {
                Optional<State> newTetraminoState = newTetraminoState(freshState);
                if (newTetraminoState.isEmpty()) {
                    ScheduledFuture<?> task = userTasks.remove(userId);
                    if (task != null) {
                        task.cancel(false);
                    }
                    return buildState(freshState.getStage(), false, freshState.getGame());
                }
                return newTetraminoState.get();
            }
            return moveDownState.get();
        });
    }

    @Override
    public Game createGame(String playerName, int playerScore) {
        return buildGame(playerName, playerScore);
    }

    // Создает пустой стакан со стартовой фигурой и один раз записывает готовый State в Hazelcast IMap
    @Override
    public State initiateState(String playerName, String userId) {
        Stage emptyStage = buildStage(makeEmptyMatrix(), getTetramino0(), 0, 0, 0);
        State initialState = buildState(emptyStage, true, createGame(playerName, 0));
        State readyState = createStateWithNewTetramino(initialState).orElse(initialState);
        userStates.put(userId, readyState);
        return readyState;
    }

    @Override
    public boolean hasUserTask(String userId) {
        ScheduledFuture<?> task = userTasks.get(userId);
        return task != null && !task.isDone();
    }

    // Атомарно выполняют мгновенный сброс фигуры вниз (Hard Drop), сдвиг или поворот по ключу userId
    @Override
    public State dropDownState(String userId) {
        return updateStateAtomically(userId, s -> dropDown(s).orElse(s));
    }

    @Override
    public State moveRightState(String userId) {
        return updateStateAtomically(userId, s -> moveRight(s).orElse(s));
    }

    @Override
    public State moveLeftState(String userId) {
        return updateStateAtomically(userId, s -> moveLeft(s).orElse(s));
    }

    @Override
    public State rotateState(String userId) {
        return updateStateAtomically(userId, s -> rotate(s).orElse(s));
    }

    @Override
    public Optional<State> newTetraminoState(State state) {
        return createStateWithNewTetramino(state);
    }

    @Override
    public SavedGame saveGame(Game game, State state) {
        return buildSavedGame(game.getPlayerName(), game.getPlayerScore(), state.getStage().getCells());
    }

    // Восстанавливает партию из SavedGame, спавнит новую фигуру и один раз сохраняет State в Hazelcast IMap
    @Override
    public State recreateStateFromSavedGame(SavedGame savedGame, String userId) {
        Game recreatedGame = buildGame(savedGame.getPlayerName(), savedGame.getPlayerScore());
        Stage recreatedStage = buildStage(savedGame.getCells(), getTetramino0(), 0, 0, recreatedGame.getPlayerScore() / 10);
        State baseState = buildState(recreatedStage, true, recreatedGame);
        State readyState = restartWithNewTetramino(baseState).orElse(baseState);
        userStates.put(userId, readyState);
        return readyState;
    }

    @Override
    public State buildState(Stage stage, boolean isRunning, Game game) {
        return new State(stage, isRunning, game);
    }

    @Override
    public Stage buildStage(char[][] cells, Tetramino tetramino, int tetraminoX, int tetraminoY, int collapsedLayersCount) {
        return new Stage(cells, tetramino, tetraminoX, tetraminoY, collapsedLayersCount);
    }

    @Override
    public char[][] drawTetraminoOnCells(State state) {
        final char[][] c = Arrays.stream(state.getStage().getCells()).map(char[]::clone).toArray(char[][]::new);
        int startY = state.getStage().getTetraminoY();
        int startX = state.getStage().getTetraminoX();
        char[][] shape = state.getStage().getTetramino().getShape();

        for (int y = 0; y < shape.length; y++) {
            for (int x = 0; x < shape[y].length; x++) {
                if (shape[y][x] != '0') {
                    c[startY + y][startX + x] = shape[y][x];
                }
            }
        }
        return c;
    }

    private char[][] makeEmptyMatrix() {
        final char[][] c = new char[HEIGHT][WIDTH];
        for (int y = 0; y < HEIGHT; y++) {
            Arrays.fill(c[y], '0');
        }
        return c;
    }

    private Tetramino getTetramino0() {
        return TETRAMINO_POOL.get('0');
    }

    private Tetramino buildTetramino(char[][] shape) {
        return new Tetramino(shape);
    }

    private Optional<State> moveLeft(State state) {
        return !checkCollision(state, -1, 0, false) ? Optional.of(moveTetraminoLeft(state)) : Optional.empty();
    }

    private Optional<State> moveRight(State state) {
        return !checkCollision(state, 1, 0, false) ? Optional.of(moveTetraminoRight(state)) : Optional.empty();
    }

    private Optional<State> moveDown(State state, int step) {
        int yToStepDown;
        for (yToStepDown = 0; (yToStepDown <= step) && (yToStepDown < HEIGHT); yToStepDown++) {
            if (checkCollision(state, 0, yToStepDown, false)) break;
        }
        return !checkCollision(state, 0, 1, false) ? Optional.of(moveTetraminoDown(state, yToStepDown - 1)) : Optional.empty();
    }

    public Optional<State> rotate(State state) {
        return !checkCollision(state, 0, 0, true) ? Optional.of(rotateTetramino(state)) : Optional.empty();
    }

    public Optional<State> dropDown(State state) {
        int yToDropDown;
        for (yToDropDown = 0; yToDropDown < HEIGHT; yToDropDown++) {
            if (checkCollision(state, 0, yToDropDown, false)) break;
        }
        return !checkCollision(state, 0, yToDropDown - 1, false) ? Optional.of(moveTetraminoDown(state, yToDropDown - 1)) : Optional.empty();
    }

    private State moveTetraminoLeft(State state) {
        return buildState(buildStage(state.getStage().getCells(), state.getStage().getTetramino(), state.getStage().getTetraminoX() - 1, state.getStage().getTetraminoY(), state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame());
    }

    private State moveTetraminoRight(State state) {
        return buildState(buildStage(state.getStage().getCells(), state.getStage().getTetramino(), state.getStage().getTetraminoX() + 1, state.getStage().getTetraminoY(), state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame());
    }

    private State moveTetraminoDown(State state, int yToMoveDown) {
        return buildState(buildStage(state.getStage().getCells(), state.getStage().getTetramino(), state.getStage().getTetraminoX(), state.getStage().getTetraminoY() + yToMoveDown, state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame());
    }

    private State rotateTetramino(State state) {
        return buildState(buildStage(state.getStage().getCells(), buildTetramino(rotateMatrix(state.getStage().getTetramino().getShape())), state.getStage().getTetraminoX(), state.getStage().getTetraminoY(), state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame());
    }

    private Optional<State> initiateTetramino(Tetramino tetramino, int x, int y, State state) {
        return Optional.of(buildState(buildStage(state.getStage().getCells(), tetramino, x, y, state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame()));
    }

    private Optional<State> createStateWithNewTetramino(State state) {
        final Tetramino t = getRandomTetramino();
        State newState = burryTetramino(state).orElse(state);

        // 🔥 ИСПРАВЛЕНИЕ БАГА: Выполняем схлопывание ровно один раз!
        Stage collapsedStage = collapseFilledLayers(newState);

        // Пересчитываем очки математически корректно, без побочных вызовов
        Game updatedGame = buildGame(newState.getGame().getPlayerName(), collapsedStage.getCollapsedLayersCount() * 10);
        newState = buildState(collapsedStage, newState.isRunning(), updatedGame);

        newState = initiateTetramino(t, (WIDTH - t.getShape().length) / 2, 0, newState).orElse(newState);
        return !checkCollision(newState, 0, 0, false) ? Optional.of(newState) : Optional.empty();
    }

    private Optional<State> restartWithNewTetramino(State state) {
        final Tetramino t = getRandomTetramino();
        State newState = burryTetramino(state).orElse(state);
        newState = initiateTetramino(t, (WIDTH - t.getShape().length) / 2, 0, newState).orElse(newState);
        return !checkCollision(newState, 0, 0, false) ? Optional.of(newState) : Optional.empty();
    }

    // Выбирает случайную фигуру из пула через ThreadLocalRandom (без общей синхронизации, как в Random)
    private Tetramino getRandomTetramino() {
        return TETRAMINO_POOL.get(TETRAMINO_KEYS[ThreadLocalRandom.current().nextInt(TETRAMINO_KEYS.length)]);
    }

    public Optional<State> burryTetramino(State state) {
        return Optional.of(buildState(buildStage(drawTetraminoOnCells(state), state.getStage().getTetramino(), state.getStage().getTetraminoX(), state.getStage().getTetraminoY(), state.getStage().getCollapsedLayersCount()), state.isRunning(), state.getGame()));
    }

    private Stage collapseFilledLayers(State state) {
        final char[][] originalCells = state.getStage().getCells();
        final char[][] newCells = new char[HEIGHT][WIDTH];

        int targetRow = HEIGHT - 1;
        int collapsedCount = 0;

        // Линейный проход снизу вверх без создания лишних объектов и стримов.
        // System.arraycopy — compiler intrinsic в HotSpot: вместо поэлементного цикла for
        // JVM компилирует его в блочное копирование памяти (с использованием SIMD-инструкций CPU,
        // та же низкоуровневая идея работы с памятью, на которую опирается и Java Vector API).
        // Исходный массив не мутируется — параллельное чтение кадра всегда видит цельный стакан. originalCells остаётся нетронутым — любой поток, который уже держит ссылку на старый State, спокойно дочитывает цельный прошлый кадр.
        for (int srcRow = HEIGHT - 1; srcRow >= 0; srcRow--) {
            if (!isFull(originalCells[srcRow])) {
                System.arraycopy(originalCells[srcRow], 0, newCells[targetRow], 0, WIDTH);
                targetRow--;
            } else {
                collapsedCount++;
            }
        }

        // Заполняем оставшиеся пустые верхние строчки
        while (targetRow >= 0) {
            Arrays.fill(newCells[targetRow], '0');
            targetRow--;
        }

        return buildStage(newCells, state.getStage().getTetramino(), state.getStage().getTetraminoX(), state.getStage().getTetraminoY(), state.getStage().getCollapsedLayersCount() + collapsedCount);
    }

    private boolean isFull(char[] row) {
        for (char cell : row) {
            if (cell == '0') return false;
        }
        return true;
    }

    // Проверяет выход фигуры за границы стакана (включая верхнюю границу nextY < 0) и пересечение с занятыми клетками
    private boolean checkCollision(State state, int dx, int dy, boolean rotate) {
        final char[][] m = rotate ? rotateMatrix(state.getStage().getTetramino().getShape()) : state.getStage().getTetramino().getShape();
        int h = m.length;
        int w = m[0].length;
        int currentY = state.getStage().getTetraminoY();
        int currentX = state.getStage().getTetraminoX();
        char[][] cells = state.getStage().getCells();

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (m[y][x] != '0') {
                    int nextY = currentY + y + dy;
                    int nextX = currentX + x + dx;

                    if (nextY < 0 || nextY >= HEIGHT || nextX < 0 || nextX >= WIDTH || cells[nextY][nextX] != '0') {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private char[][] rotateMatrix(char[][] m) {
        int h = m.length;
        int w = m[0].length;
        char[][] t = new char[h][w];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                t[w - x - 1][y] = m[y][x];
            }
        }
        return t;
    }

    private Game buildGame(String playerName, int playerScore) {
        return new Game(playerName, playerScore);
    }

    private SavedGame buildSavedGame(String playerName, int playerScore, char[][] cells) {
        return new SavedGame(playerName, playerScore, cells);
    }

    private int getStepDown(State state) {
        return state.getGame() == null ? 1 : state.getGame().getPlayerScore() / 10 + 1;
    }
}
