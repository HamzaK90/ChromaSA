package chromasa;

import chromasa.GraphModel.Edge;

import java.util.List;
import java.util.Random;

/**
 * Simulated annealing for graph coloring.
 *
 * <p>Deliberately free of any Swing dependency: the solver receives an immutable snapshot of the
 * graph, reports progress through a {@link Listener}, and returns a finished color array. That
 * makes it runnable headlessly in tests and keeps it off the event dispatch thread's data.
 *
 * <h2>Energy</h2>
 * The energy of a coloring is the number of edges whose endpoints share a color, so zero energy
 * is a valid coloring. A single recolor changes the energy by at most the degree of that node,
 * so the interesting temperature range is small &mdash; see the note on scale below.
 *
 * <h2>Acceptance</h2>
 * The standard Metropolis rule: a move that lowers the energy is always taken, and a move that
 * raises it by {@code delta} is taken with probability {@code exp(-delta / T)}.
 *
 * <h2>A note on temperature scale</h2>
 * Because {@code delta} is a small integer (typically 1 or 2), {@code exp(-1/T)} is what matters:
 * at {@code T = 1000} it is 0.999, so <em>every</em> uphill move is accepted and the search is
 * indistinguishable from a random walk. Meaningful annealing happens roughly between
 * {@code T = 3} (72% uphill acceptance) and {@code T = 0.1} (0.005%). The defaults here are
 * chosen for that range, and {@link #MIN_TEMPERATURE} stops the run once the search has gone
 * genuinely cold rather than while it is still accepting a third of all uphill moves.
 */
public final class SimulatedAnnealing {

    /** Iteration budget. Every schedule is bounded by this, whether or not it reaches the floor. */
    public static final int MAX_ITERATIONS = 1200;

    /** The run stops once the temperature drops here; at this point uphill moves are effectively off. */
    public static final double MIN_TEMPERATURE = 0.01;

    /** Default starting temperature: hot enough to escape local minima, not so hot it is a random walk. */
    public static final double DEFAULT_TEMPERATURE = 10.0;

    /** How the temperature falls with the iteration count. */
    public enum Schedule {

        /**
         * Geometric cooling, {@code T(i) = T0 * a^i}. The rate {@code a} must lie in {@code (0, 1)};
         * values near 1 cool slowly and search more.
         */
        EXPONENTIAL("Exponential Decay", "Cooling Rate (a):", 0.99,
                "Geometric cooling: T(i) = T0 * a^i, with 0 < a < 1. Nearer 1 cools more slowly.") {
            @Override
            public double temperatureAt(double initialTemperature, double rate, int iteration) {
                return initialTemperature * Math.pow(rate, iteration);
            }

            @Override
            public boolean isValidRate(double rate) {
                return rate > 0.0 && rate < 1.0;
            }

            @Override
            public String rateRequirement() {
                return "Cooling rate must be between 0 and 1 (exclusive).";
            }
        },

        /**
         * Boltzmann cooling, {@code T(i) = T0 / (1 + c * ln(1 + i))}. This is the schedule with the
         * classic convergence guarantee, and it is genuinely slow: with {@code c = 1} the
         * temperature has only fallen by a factor of eight after 1200 iterations, so the run ends
         * on the iteration budget rather than on the temperature floor. Raise {@code c} to cool
         * harder.
         */
        LOGARITHMIC("Logarithmic Decay", "Log Factor (c):", 1.0,
                "Boltzmann cooling: T(i) = T0 / (1 + c * ln(1 + i)), with c > 0. Larger c cools faster.") {
            @Override
            public double temperatureAt(double initialTemperature, double rate, int iteration) {
                return initialTemperature / (1.0 + rate * Math.log(1.0 + iteration));
            }

            @Override
            public boolean isValidRate(double rate) {
                return rate > 0.0;
            }

            @Override
            public String rateRequirement() {
                return "Log factor must be greater than 0.";
            }
        };

        private final String displayName;
        private final String rateLabel;
        private final double defaultRate;
        private final String description;

        Schedule(String displayName, String rateLabel, double defaultRate, String description) {
            this.displayName = displayName;
            this.rateLabel = rateLabel;
            this.defaultRate = defaultRate;
            this.description = description;
        }

        /** Temperature at a given iteration. A closed form, so it cannot drift or depend on history. */
        public abstract double temperatureAt(double initialTemperature, double rate, int iteration);

        public abstract boolean isValidRate(double rate);

        public abstract String rateRequirement();

        /** Label for the second parameter, which means something different per schedule. */
        public String rateLabel() {
            return rateLabel;
        }

        public double defaultRate() {
            return defaultRate;
        }

        public String description() {
            return description;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    /** Everything the solver needs to know about how to cool. */
    public record Parameters(double initialTemperature, double rate, Schedule schedule,
                             int maxIterations, double minTemperature) {

        public Parameters {
            if (!(initialTemperature > 0.0) || Double.isInfinite(initialTemperature)) {
                throw new IllegalArgumentException("initial temperature must be a positive number");
            }
            if (!schedule.isValidRate(rate)) {
                throw new IllegalArgumentException(schedule.rateRequirement());
            }
            if (maxIterations <= 0) {
                throw new IllegalArgumentException("max iterations must be positive");
            }
            if (!(minTemperature > 0.0)) {
                throw new IllegalArgumentException("min temperature must be positive");
            }
            if (initialTemperature <= minTemperature) {
                throw new IllegalArgumentException(
                        "Initial temperature must be greater than " + minTemperature
                                + ", otherwise the run is over before it starts.");
            }
        }

        public Parameters(double initialTemperature, double rate, Schedule schedule) {
            this(initialTemperature, rate, schedule, MAX_ITERATIONS, MIN_TEMPERATURE);
        }
    }

    /** A snapshot of the search, handed to the listener once per iteration. */
    public record Progress(int iteration, int energy, int bestEnergy, double temperature, int[] colors) {}

    /** The outcome of a run. {@code colors} is always the best coloring seen, not the last one. */
    public record Result(int[] colors, int bestEnergy, int iterations, boolean solved, boolean stopped) {}

    /**
     * Receives one callback per iteration. It may block &mdash; the UI uses that to pace the
     * animation &mdash; and it can end the run in either of two ways: by returning {@code false}
     * (a clean stop, e.g. the user pressing Stop) or by throwing {@link InterruptedException}
     * (a genuine thread interrupt). Either way the best coloring found so far is still returned.
     */
    @FunctionalInterface
    public interface Listener {

        /** @return {@code true} to keep annealing, {@code false} to stop now */
        boolean onProgress(Progress progress) throws InterruptedException;

        Listener NONE = progress -> true;
    }

    private final Parameters parameters;
    private final Random random;

    public SimulatedAnnealing(Parameters parameters, Random random) {
        this.parameters = parameters;
        this.random = random;
    }

    public Parameters parameters() {
        return parameters;
    }

    public Result run(List<Edge> edges, int[] startColors) {
        return run(edges, startColors, Listener.NONE);
    }

    /**
     * Anneals {@code startColors} towards a valid coloring of {@code edges}.
     *
     * <p>The run ends on the first of: a valid coloring, the temperature floor, the iteration
     * budget, or interruption. Neither argument is modified.
     */
    public Result run(List<Edge> edges, int[] startColors, Listener listener) {
        int[] colors = startColors.clone();
        int bestEnergy = GraphModel.energy(edges, colors);
        int[] bestColors = colors.clone();

        if (edges.isEmpty() || bestEnergy == 0) {
            return new Result(bestColors, bestEnergy, 0, bestEnergy == 0, false);
        }

        int[][] neighbors = adjacency(edges, colors.length);
        int energy = bestEnergy;
        double temperature = parameters.initialTemperature();
        int iteration = 0;
        boolean stopped = false;

        try {
            while (iteration < parameters.maxIterations()
                    && temperature > parameters.minTemperature()
                    && bestEnergy > 0) {

                if (Thread.currentThread().isInterrupted()) {
                    stopped = true;
                    break;
                }

                // Propose a move: recolor one endpoint of a random edge. Either endpoint is
                // eligible; always taking the first would bias the search.
                Edge edge = edges.get(random.nextInt(edges.size()));
                int node = random.nextBoolean() ? edge.a() : edge.b();
                int oldColor = colors[node];
                int newColor = (oldColor + 1 + random.nextInt(GraphModel.COLOR_COUNT - 1))
                        % GraphModel.COLOR_COUNT;

                // Only this node's incident edges can change, so the energy delta is local --
                // O(degree) instead of re-scanning every edge in the graph.
                int delta = conflicts(neighbors[node], colors, newColor)
                        - conflicts(neighbors[node], colors, oldColor);

                if (delta < 0 || Math.exp(-delta / temperature) > random.nextDouble()) {
                    colors[node] = newColor;
                    energy += delta;
                    if (energy < bestEnergy) {
                        bestEnergy = energy;
                        bestColors = colors.clone();
                    }
                }

                iteration++;
                temperature = parameters.schedule().temperatureAt(
                        parameters.initialTemperature(), parameters.rate(), iteration);

                if (!listener.onProgress(
                        new Progress(iteration, energy, bestEnergy, temperature, colors.clone()))) {
                    stopped = true;
                    break;
                }
            }
        } catch (InterruptedException e) {
            // Restore the flag so callers up the stack can still see the cancellation, and fall
            // through to return the best coloring found before we were stopped.
            Thread.currentThread().interrupt();
            stopped = true;
        }

        return new Result(bestColors, bestEnergy, iteration, bestEnergy == 0, stopped);
    }

    /** How many neighbors of a node currently hold {@code color}. */
    private static int conflicts(int[] nodeNeighbors, int[] colors, int color) {
        int count = 0;
        for (int neighbor : nodeNeighbors) {
            if (colors[neighbor] == color) {
                count++;
            }
        }
        return count;
    }

    static int[][] adjacency(List<Edge> edges, int nodeCount) {
        int[] degree = new int[nodeCount];
        for (Edge edge : edges) {
            degree[edge.a()]++;
            degree[edge.b()]++;
        }
        int[][] neighbors = new int[nodeCount][];
        for (int i = 0; i < nodeCount; i++) {
            neighbors[i] = new int[degree[i]];
        }
        int[] filled = new int[nodeCount];
        for (Edge edge : edges) {
            neighbors[edge.a()][filled[edge.a()]++] = edge.b();
            neighbors[edge.b()][filled[edge.b()]++] = edge.a();
        }
        return neighbors;
    }
}
