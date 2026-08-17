package chromasa;

import chromasa.GraphModel.Edge;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphModelTest {

    private GraphModel model() {
        return new GraphModel(new Random(7));
    }

    private GraphModel triangle() {
        GraphModel model = model();
        model.addNode(new Point(0, 0));
        model.addNode(new Point(50, 0));
        model.addNode(new Point(25, 40));
        model.addEdge(0, 1);
        model.addEdge(1, 2);
        model.addEdge(0, 2);
        return model;
    }

    @Test
    void everyNodeStartsWithAValidColor() {
        GraphModel model = model();
        for (int i = 0; i < 50; i++) {
            int index = model.addNode(new Point(i, i));
            assertEquals(i, index);
            int color = model.colorOf(index);
            assertTrue(color >= 0 && color < GraphModel.COLOR_COUNT, "color out of range: " + color);
        }
    }

    @Test
    void edgeIsUndirectedAndRejectsSelfLoops() {
        assertEquals(new Edge(1, 4), new Edge(4, 1));
        assertEquals(1, new Edge(4, 1).a());
        assertEquals(4, new Edge(4, 1).b());
        assertThrows(IllegalArgumentException.class, () -> new Edge(2, 2));
    }

    @Test
    void duplicateAndSelfEdgesAreRejected() {
        GraphModel model = triangle();
        assertEquals(3, model.edgeCount());

        assertFalse(model.addEdge(0, 1), "the same edge again");
        assertFalse(model.addEdge(1, 0), "the same edge reversed");
        assertFalse(model.addEdge(2, 2), "a self-loop");
        assertEquals(3, model.edgeCount());
    }

    @Test
    void energyCountsEachConflictingEdgeOnce() {
        GraphModel model = triangle();

        model.applyColors(new int[] {0, 0, 0});
        assertEquals(3, model.energy());

        model.applyColors(new int[] {0, 1, 2});
        assertEquals(0, model.energy());

        model.applyColors(new int[] {0, 0, 2});
        assertEquals(1, model.energy());
    }

    @Test
    void conflictReportingMatchesTheEnergy() {
        GraphModel model = triangle();
        model.applyColors(new int[] {0, 0, 2});

        long conflicting = model.edges().stream().filter(model::isConflicting).count();
        assertEquals(model.energy(), conflicting);
    }

    @Test
    void applyColorsRejectsAWrongLengthArray() {
        GraphModel model = triangle();
        assertThrows(IllegalArgumentException.class, () -> model.applyColors(new int[] {0, 1}));
    }

    @Test
    void snapshotsAreIndependentOfTheModel() {
        GraphModel model = triangle();
        int[] colors = model.colorSnapshot();
        List<Edge> edges = model.edgeSnapshot();

        model.applyColors(new int[] {1, 1, 1});
        model.addNode(new Point(9, 9));

        assertEquals(3, colors.length, "the color snapshot must not grow with the model");
        assertEquals(3, edges.size());
        assertNotSame(colors, model.colorSnapshot());
    }

    @Test
    void clearResetsEverything() {
        GraphModel model = triangle();
        model.clear();

        assertTrue(model.isEmpty());
        assertEquals(0, model.nodeCount());
        assertEquals(0, model.edgeCount());
        assertEquals(0, model.energy());
        assertEquals(0, model.colorSnapshot().length);

        // Indices from before the clear must not survive: re-adding starts over at 0.
        assertEquals(0, model.addNode(new Point(1, 1)));
    }

    @Test
    void edgesAfterClearCanBeAddedAgain() {
        GraphModel model = triangle();
        model.clear();
        model.addNode(new Point(0, 0));
        model.addNode(new Point(1, 1));
        assertTrue(model.addEdge(0, 1), "the old edge index must not linger after a clear");
    }
}
