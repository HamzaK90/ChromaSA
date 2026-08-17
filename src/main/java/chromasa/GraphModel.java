package chromasa;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * The graph being colored: node positions, undirected edges, and one color per node.
 *
 * <p>This class is confined to the Swing event dispatch thread. The solver never touches it
 * directly &mdash; it is handed immutable snapshots ({@link #edgeSnapshot()},
 * {@link #colorSnapshot()}) and returns a finished color array, which keeps the background
 * worker and the painter off each other's data.
 */
public final class GraphModel {

    /** Number of colors available to the solver. Three is the classic graph-coloring case. */
    public static final int COLOR_COUNT = 3;

    /**
     * An undirected edge. The compact constructor rejects self-loops and orders the endpoints
     * so that {@code A-B} and {@code B-A} are the same value &mdash; which is what makes
     * duplicate-edge detection a simple set lookup.
     */
    public record Edge(int a, int b) {
        public Edge {
            if (a == b) {
                throw new IllegalArgumentException("self-loop at node " + a);
            }
            if (a > b) {
                int swap = a;
                a = b;
                b = swap;
            }
        }
    }

    private final List<Point> nodes = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();
    private final Set<Edge> edgeIndex = new HashSet<>();
    private final Random random;
    private int[] colors = new int[0];

    public GraphModel(Random random) {
        this.random = random;
    }

    public int nodeCount() {
        return nodes.size();
    }

    public int edgeCount() {
        return edges.size();
    }

    public boolean isEmpty() {
        return nodes.isEmpty();
    }

    public Point node(int index) {
        return nodes.get(index);
    }

    /** Live read-only view, for painting. Do not hand this to another thread. */
    public List<Edge> edges() {
        return Collections.unmodifiableList(edges);
    }

    /** Immutable copy, safe to hand to the solver thread. {@code Edge} is itself immutable. */
    public List<Edge> edgeSnapshot() {
        return List.copyOf(edges);
    }

    public int colorOf(int index) {
        return colors[index];
    }

    public int[] colorSnapshot() {
        return colors.clone();
    }

    /**
     * Adds a node at {@code point} with a random starting color.
     *
     * <p>Every node always holds a valid color in {@code [0, COLOR_COUNT)}. There is no
     * "uncolored" sentinel: an uncolored graph would otherwise report the perfect energy of
     * zero while showing nothing meaningful.
     *
     * @return the index of the new node
     */
    public int addNode(Point point) {
        nodes.add(new Point(point));
        colors = Arrays.copyOf(colors, nodes.size());
        colors[nodes.size() - 1] = random.nextInt(COLOR_COUNT);
        return nodes.size() - 1;
    }

    /**
     * Connects two nodes.
     *
     * @return {@code true} if the edge was added; {@code false} for a self-loop or an edge that
     *         already exists in either direction (a duplicate would double-count in the energy)
     */
    public boolean addEdge(int a, int b) {
        if (a == b) {
            return false;
        }
        Edge edge = new Edge(a, b);
        if (!edgeIndex.add(edge)) {
            return false;
        }
        edges.add(edge);
        return true;
    }

    /** Replaces every color at once, e.g. with the solver's result. */
    public void applyColors(int[] newColors) {
        if (newColors.length != nodes.size()) {
            throw new IllegalArgumentException(
                    "expected " + nodes.size() + " colors but got " + newColors.length);
        }
        colors = newColors.clone();
    }

    public void clear() {
        nodes.clear();
        edges.clear();
        edgeIndex.clear();
        colors = new int[0];
    }

    /** Number of edges whose endpoints share a color. Zero means a valid coloring. */
    public int energy() {
        return energy(edges, colors);
    }

    public boolean isConflicting(Edge edge) {
        return colors[edge.a()] == colors[edge.b()];
    }

    /** Pure energy function, shared by the model and the solver so they can never disagree. */
    public static int energy(List<Edge> edges, int[] colors) {
        int energy = 0;
        for (Edge edge : edges) {
            if (colors[edge.a()] == colors[edge.b()]) {
                energy++;
            }
        }
        return energy;
    }
}
