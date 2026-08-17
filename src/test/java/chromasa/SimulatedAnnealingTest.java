package chromasa;

import chromasa.GraphModel.Edge;
import chromasa.SimulatedAnnealing.Parameters;
import chromasa.SimulatedAnnealing.Result;
import chromasa.SimulatedAnnealing.Schedule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedAnnealingTest {

    private static final long SEED = 20240517L;

    /** A cycle of {@code n} nodes. Odd cycles need all three colors; even ones need two. */
    private static List<Edge> cycle(int n) {
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            edges.add(new Edge(i, (i + 1) % n));
        }
        return edges;
    }

    /** The complete graph on {@code n} nodes. */
    private static List<Edge> complete(int n) {
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                edges.add(new Edge(i, j));
            }
        }
        return edges;
    }

    private static int[] allSameColor(int n) {
        return new int[n];
    }

    private static SimulatedAnnealing annealer(Schedule schedule) {
        return new SimulatedAnnealing(
                new Parameters(SimulatedAnnealing.DEFAULT_TEMPERATURE, schedule.defaultRate(), schedule),
                new Random(SEED));
    }

    // ------------------------------------------------------------------ solving

    @ParameterizedTest
    @EnumSource(Schedule.class)
    void solvesATriangle(Schedule schedule) {
        List<Edge> edges = cycle(3);
        Result result = annealer(schedule).run(edges, allSameColor(3));

        assertTrue(result.solved(), schedule + " left " + result.bestEnergy() + " conflicts");
        assertEquals(0, GraphModel.energy(edges, result.colors()));
    }

    @ParameterizedTest
    @EnumSource(Schedule.class)
    void solvesAnOddCycle(Schedule schedule) {
        List<Edge> edges = cycle(9);
        Result result = annealer(schedule).run(edges, allSameColor(9));

        assertTrue(result.solved(), schedule + " left " + result.bestEnergy() + " conflicts");
        assertEquals(0, GraphModel.energy(edges, result.colors()));
    }

    @Test
    void solvesALargerThreeColorableGraph() {
        // Two triangles joined by a bridge: still 3-colorable, but with more room to get stuck.
        List<Edge> edges = new ArrayList<>(cycle(3));
        edges.add(new Edge(3, 4));
        edges.add(new Edge(4, 5));
        edges.add(new Edge(3, 5));
        edges.add(new Edge(2, 3));

        Result result = annealer(Schedule.EXPONENTIAL).run(edges, allSameColor(6));
        assertTrue(result.solved(), "left " + result.bestEnergy() + " conflicts");
    }

    @Test
    void reportsFailureOnAGraphThatIsNotThreeColorable() {
        // K4 needs four colors, so at least one edge must always conflict.
        List<Edge> edges = complete(4);
        Result result = annealer(Schedule.EXPONENTIAL).run(edges, allSameColor(4));

        assertFalse(result.solved());
        assertEquals(1, result.bestEnergy(), "one unavoidable conflict, and it should find that minimum");
    }

    // ------------------------------------------------------------------ invariants

    @Test
    void returnedColorsAreTheBestOnesSeen() {
        List<Edge> edges = complete(4);
        Result result = annealer(Schedule.EXPONENTIAL).run(edges, allSameColor(4));

        // The reported score must describe the coloring that is actually returned -- otherwise
        // the UI shows one number and paints a different graph.
        assertEquals(result.bestEnergy(), GraphModel.energy(edges, result.colors()));
    }

    @Test
    void incrementalEnergyMatchesAFullRecount() {
        List<Edge> edges = cycle(11);
        AtomicInteger checked = new AtomicInteger();

        annealer(Schedule.EXPONENTIAL).run(edges, allSameColor(11), progress -> {
            // The solver tracks energy by local delta; it must never drift from the real value.
            assertEquals(GraphModel.energy(edges, progress.colors()), progress.energy(),
                    "energy drifted at iteration " + progress.iteration());
            checked.incrementAndGet();
            return true;
        });

        assertTrue(checked.get() > 0, "the listener should have been called");
    }

    @Test
    void theInputColorsAreNeverModified() {
        int[] start = allSameColor(5);
        int[] untouched = start.clone();

        annealer(Schedule.EXPONENTIAL).run(cycle(5), start);

        assertArrayEqualsMessage(untouched, start);
    }

    @Test
    void aGraphWithNoEdgesFinishesImmediately() {
        Result result = annealer(Schedule.EXPONENTIAL).run(List.of(), allSameColor(4));

        assertTrue(result.solved());
        assertEquals(0, result.iterations());
        assertEquals(0, result.bestEnergy());
    }

    @Test
    void stopsAsSoonAsAValidColoringIsFound() {
        Result result = annealer(Schedule.EXPONENTIAL).run(cycle(3), allSameColor(3));

        // No point burning the rest of the budget once the energy cannot improve.
        assertTrue(result.solved());
        assertTrue(result.iterations() < SimulatedAnnealing.MAX_ITERATIONS,
                "should have stopped early, ran " + result.iterations() + " iterations");
    }

    @Test
    void aListenerCanStopTheRunAndKeepItsBestResult() {
        List<Edge> edges = complete(4);
        Result result = annealer(Schedule.EXPONENTIAL).run(edges, allSameColor(4),
                progress -> progress.iteration() < 5);

        assertTrue(result.stopped());
        assertEquals(5, result.iterations());
        assertEquals(result.bestEnergy(), GraphModel.energy(edges, result.colors()));
        assertFalse(Thread.currentThread().isInterrupted(),
                "a clean stop must not leave the thread's interrupt flag set");
    }

    // ------------------------------------------------------------------ cooling schedules

    @ParameterizedTest
    @EnumSource(Schedule.class)
    void temperatureFallsMonotonically(Schedule schedule) {
        double previous = SimulatedAnnealing.DEFAULT_TEMPERATURE;
        for (int i = 1; i <= SimulatedAnnealing.MAX_ITERATIONS; i++) {
            double current = schedule.temperatureAt(
                    SimulatedAnnealing.DEFAULT_TEMPERATURE, schedule.defaultRate(), i);
            assertTrue(current < previous,
                    schedule + " did not cool at iteration " + i + ": " + current + " >= " + previous);
            previous = current;
        }
    }

    @Test
    void exponentialCoolingReachesTheFloorWithinTheBudget() {
        double floor = Schedule.EXPONENTIAL.temperatureAt(
                SimulatedAnnealing.DEFAULT_TEMPERATURE, 0.99, SimulatedAnnealing.MAX_ITERATIONS);
        assertTrue(floor <= SimulatedAnnealing.MIN_TEMPERATURE,
                "expected the run to go cold, ended at T = " + floor);
    }

    @Test
    void logarithmicCoolingIsBoundedAndCanBeMadeToReachTheFloor() {
        // Boltzmann cooling with c = 1 is famously slow: after the full budget it has only
        // dropped by about a factor of eight, so the iteration cap is what ends the run.
        double slow = Schedule.LOGARITHMIC.temperatureAt(
                SimulatedAnnealing.DEFAULT_TEMPERATURE, 1.0, SimulatedAnnealing.MAX_ITERATIONS);
        assertTrue(slow > SimulatedAnnealing.MIN_TEMPERATURE);
        assertTrue(slow < SimulatedAnnealing.DEFAULT_TEMPERATURE / 8.0, "ended at T = " + slow);

        // Raising c cools it properly, which is the point of exposing the factor.
        double fast = Schedule.LOGARITHMIC.temperatureAt(
                SimulatedAnnealing.DEFAULT_TEMPERATURE, 200.0, SimulatedAnnealing.MAX_ITERATIONS);
        assertTrue(fast <= SimulatedAnnealing.MIN_TEMPERATURE, "ended at T = " + fast);
    }

    @Test
    void aRunAlwaysTerminates() {
        // Whatever the schedule, the iteration budget is a hard ceiling.
        Result result = new SimulatedAnnealing(
                new Parameters(1000.0, 1.0, Schedule.LOGARITHMIC), new Random(SEED))
                .run(complete(4), allSameColor(4));

        assertTrue(result.iterations() <= SimulatedAnnealing.MAX_ITERATIONS);
        assertEquals(SimulatedAnnealing.MAX_ITERATIONS, result.iterations(),
                "a hot log schedule should use the whole budget rather than stopping early");
    }

    // ------------------------------------------------------------------ parameter validation

    @Test
    void parametersRejectNonsenseValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(0.0, 0.99, Schedule.EXPONENTIAL), "zero temperature");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(-5.0, 0.99, Schedule.EXPONENTIAL), "negative temperature");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(10.0, 1.0, Schedule.EXPONENTIAL), "a rate of 1 never cools");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(10.0, 1.5, Schedule.EXPONENTIAL), "a rate above 1 heats up");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(10.0, 0.0, Schedule.EXPONENTIAL), "a rate of 0 is an instant freeze");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(10.0, -1.0, Schedule.LOGARITHMIC), "a negative log factor");
        assertThrows(IllegalArgumentException.class,
                () -> new Parameters(Double.NaN, 0.99, Schedule.EXPONENTIAL), "NaN temperature");
    }

    @Test
    void aLogFactorAboveOneIsAllowed() {
        // The log factor is not a ratio, so it is not capped at 1 the way the cooling rate is.
        Parameters parameters = new Parameters(10.0, 50.0, Schedule.LOGARITHMIC);
        assertEquals(50.0, parameters.rate());
    }

    @Test
    void adjacencyListsEveryNeighbourOnce() {
        int[][] adjacency = SimulatedAnnealing.adjacency(cycle(4), 4);

        assertEquals(4, adjacency.length);
        for (int[] neighbours : adjacency) {
            assertEquals(2, neighbours.length, "each node in a 4-cycle has two neighbours");
        }
        assertArrayEqualsMessage(new int[] {1, 3}, sorted(adjacency[0]));
        assertArrayEqualsMessage(new int[] {0, 2}, sorted(adjacency[1]));
    }

    private static int[] sorted(int[] values) {
        int[] copy = values.clone();
        Arrays.sort(copy);
        return copy;
    }

    private static void assertArrayEqualsMessage(int[] expected, int[] actual) {
        assertEquals(Arrays.toString(expected), Arrays.toString(actual));
    }
}
