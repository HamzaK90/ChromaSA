package chromasa;

import chromasa.GraphModel.Edge;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;

/** Draws the graph. Rendering only &mdash; it owns no state beyond what is on screen. */
final class GraphPanel extends JPanel {

    static final int NODE_RADIUS = 13;

    /** Click tolerance. Larger than the node so near-misses select rather than create. */
    static final int HIT_RADIUS = 20;

    private static final Color[] PALETTE = {
            new Color(214, 69, 65),    // 0
            new Color(58, 157, 84),    // 1
            new Color(58, 116, 214)    // 2
    };
    private static final Color CONFLICT_EDGE = new Color(214, 69, 65);
    private static final Color SATISFIED_EDGE = new Color(150, 156, 166);
    private static final Color NODE_OUTLINE = new Color(38, 42, 51);
    private static final Color HINT_TEXT = new Color(150, 156, 166);
    private static final Color SELECTION_RING = new Color(255, 168, 38);

    private static final Font LABEL_FONT = new Font("SansSerif", Font.BOLD, 12);
    private static final Font HINT_FONT = new Font("SansSerif", Font.PLAIN, 15);

    private final GraphModel model;
    private int selectedNode = -1;

    GraphPanel(GraphModel model) {
        this.model = model;
        setBackground(Color.WHITE);
        setBorder(javax.swing.BorderFactory.createLineBorder(new Color(210, 214, 220), 1));
    }

    void setSelectedNode(int index) {
        if (selectedNode != index) {
            selectedNode = index;
            repaint();
        }
    }

    int selectedNode() {
        return selectedNode;
    }

    /** Index of the node under {@code point}, or -1 if the click landed on empty canvas. */
    int findNodeAt(Point point) {
        // Backwards, so the most recently added node wins where two overlap.
        for (int i = model.nodeCount() - 1; i >= 0; i--) {
            if (point.distance(model.node(i)) < HIT_RADIUS) {
                return i;
            }
        }
        return -1;
    }

    static Color colorFor(int color) {
        return color >= 0 && color < PALETTE.length ? PALETTE[color] : Color.GRAY;
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            if (model.isEmpty()) {
                drawHint(g2);
                return;
            }
            // Edges first, so they pass behind the nodes instead of across their faces.
            drawEdges(g2);
            drawNodes(g2);
        } finally {
            g2.dispose();
        }
    }

    private void drawHint(Graphics2D g2) {
        g2.setFont(HINT_FONT);
        g2.setColor(HINT_TEXT);
        String[] lines = {
                "Click empty space to add a node.",
                "Click one node then another to connect them.",
                "Then press Start to anneal."
        };
        FontMetrics metrics = g2.getFontMetrics();
        int lineHeight = metrics.getHeight();
        int y = (getHeight() - lines.length * lineHeight) / 2 + metrics.getAscent();
        for (String line : lines) {
            g2.drawString(line, (getWidth() - metrics.stringWidth(line)) / 2, y);
            y += lineHeight;
        }
    }

    private void drawEdges(Graphics2D g2) {
        for (Edge edge : model.edges()) {
            Point p1 = model.node(edge.a());
            Point p2 = model.node(edge.b());
            // A conflicting edge is exactly one unit of energy, drawn so the score is visible
            // on the canvas rather than only in the status bar.
            boolean conflicting = model.isConflicting(edge);
            g2.setColor(conflicting ? CONFLICT_EDGE : SATISFIED_EDGE);
            g2.setStroke(new BasicStroke(conflicting ? 3.0f : 1.4f));
            g2.drawLine(p1.x, p1.y, p2.x, p2.y);
        }
    }

    private void drawNodes(Graphics2D g2) {
        g2.setFont(LABEL_FONT);
        FontMetrics metrics = g2.getFontMetrics();
        for (int i = 0; i < model.nodeCount(); i++) {
            Point p = model.node(i);

            if (i == selectedNode) {
                g2.setColor(SELECTION_RING);
                g2.setStroke(new BasicStroke(3.0f));
                int r = NODE_RADIUS + 5;
                g2.drawOval(p.x - r, p.y - r, r * 2, r * 2);
            }

            g2.setColor(colorFor(model.colorOf(i)));
            g2.fillOval(p.x - NODE_RADIUS, p.y - NODE_RADIUS, NODE_RADIUS * 2, NODE_RADIUS * 2);
            g2.setColor(NODE_OUTLINE);
            g2.setStroke(new BasicStroke(1.5f));
            g2.drawOval(p.x - NODE_RADIUS, p.y - NODE_RADIUS, NODE_RADIUS * 2, NODE_RADIUS * 2);

            String label = Integer.toString(i);
            g2.setColor(Color.WHITE);
            g2.drawString(label,
                    p.x - metrics.stringWidth(label) / 2,
                    p.y + (metrics.getAscent() - metrics.getDescent()) / 2);
        }
    }
}
