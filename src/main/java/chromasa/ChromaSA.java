package chromasa;

import chromasa.GraphModel.Edge;
import chromasa.SimulatedAnnealing.Parameters;
import chromasa.SimulatedAnnealing.Progress;
import chromasa.SimulatedAnnealing.Result;
import chromasa.SimulatedAnnealing.Schedule;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutionException;

/**
 * ChromaSA &mdash; an interactive visualizer for solving graph coloring with simulated annealing.
 *
 * <p>Build a graph by clicking, then watch the annealer search for a coloring in which no edge
 * joins two nodes of the same color. Conflicting edges are drawn in red, so the energy being
 * minimized is visible on the canvas.
 *
 * <p>This class owns the UI and nothing else. The graph lives in {@link GraphModel} (confined to
 * the event dispatch thread), the search lives in {@link SimulatedAnnealing} (which never touches
 * Swing), and the two meet only through immutable snapshots passed to the background worker.
 */
public final class ChromaSA extends JFrame {

    private static final Color PANEL_BACKGROUND = new Color(246, 248, 251);
    private static final Color START_COLOR = new Color(58, 116, 214);
    private static final Color STOP_COLOR = new Color(214, 132, 46);
    private static final Color CLEAR_COLOR = new Color(180, 82, 78);
    private static final Font LABEL_FONT = new Font("SansSerif", Font.PLAIN, 12);
    private static final Font STATUS_FONT = new Font("SansSerif", Font.BOLD, 12);

    private final GraphModel model = new GraphModel(new Random());
    private final GraphPanel canvas = new GraphPanel(model);

    private final JTextField temperatureField = styledField(
            format(SimulatedAnnealing.DEFAULT_TEMPERATURE), 6);
    private final JTextField rateField = styledField(format(Schedule.EXPONENTIAL.defaultRate()), 6);
    private final JLabel rateLabel = new JLabel(Schedule.EXPONENTIAL.rateLabel());
    private final JComboBox<Schedule> scheduleCombo = new JComboBox<>(Schedule.values());
    private final JSlider speedSlider = new JSlider(0, 50, 15);

    private final JButton startButton = styledButton("Start", START_COLOR);
    private final JButton stopButton = styledButton("Stop", STOP_COLOR);
    private final JButton clearButton = styledButton("Clear", CLEAR_COLOR);

    // Each metric is sized for its widest possible value. Without that, the labels resize as the
    // numbers change and the whole status bar jitters once per iteration.
    private final JLabel iterationLabel = statusLabel("Iteration: 8888 / 8888");
    private final JLabel energyLabel = statusLabel("Energy: 8888");
    private final JLabel bestEnergyLabel = statusLabel("Best: 8888");
    private final JLabel temperatureLabel = statusLabel("Temp: 0.0000e-00");
    private final JLabel outcomeLabel = statusLabel(null);

    /** Read by the solver thread every iteration, written by the EDT as the slider moves. */
    private volatile int delayMillis = speedSlider.getValue();

    /** Set by Stop; the solver's listener sees it and ends the run cleanly. */
    private volatile boolean stopRequested;

    private boolean running;

    public ChromaSA() {
        super("ChromaSA - Graph Coloring by Simulated Annealing");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        add(canvas, BorderLayout.CENTER);
        add(buildSouthPanel(), BorderLayout.SOUTH);

        canvas.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                // The solver is reading the graph; editing it mid-run would race with the worker.
                if (!running) {
                    handleClick(e.getPoint());
                }
            }
        });

        startButton.addActionListener(e -> startColoring());
        stopButton.addActionListener(e -> requestStop());
        clearButton.addActionListener(e -> clearGraph());
        scheduleCombo.addActionListener(e -> onScheduleChanged());
        speedSlider.addChangeListener(e -> delayMillis = speedSlider.getValue());

        setRunning(false);
        resetStatus();

        setMinimumSize(new Dimension(900, 560));
        setSize(1120, 720);
        setLocationRelativeTo(null);
    }

    // ---------------------------------------------------------------- graph editing

    private void handleClick(Point point) {
        int clicked = canvas.findNodeAt(point);
        if (clicked == -1) {
            model.addNode(point);
            canvas.setSelectedNode(-1);
        } else if (canvas.selectedNode() == -1) {
            canvas.setSelectedNode(clicked);
        } else if (canvas.selectedNode() == clicked) {
            canvas.setSelectedNode(-1); // clicking the selected node again deselects it
        } else {
            outcomeLabel.setText(model.addEdge(canvas.selectedNode(), clicked)
                    ? " "
                    : "Those nodes are already connected.");
            canvas.setSelectedNode(-1);
        }
        updateEnergyDisplay();
        canvas.repaint();
    }

    private void clearGraph() {
        model.clear();
        canvas.setSelectedNode(-1);
        resetStatus();
        canvas.repaint();
    }

    // ---------------------------------------------------------------- solving

    private void startColoring() {
        if (model.isEmpty()) {
            warn("Add some nodes first - click anywhere on the canvas.");
            return;
        }
        if (model.edgeCount() == 0) {
            warn("Connect some nodes first - click one node, then another.");
            return;
        }

        Parameters parameters;
        try {
            parameters = readParameters();
        } catch (NumberFormatException e) {
            warn("Initial temperature and " + selectedSchedule().rateLabel().toLowerCase(Locale.ROOT)
                    + " must be numbers.");
            return;
        } catch (IllegalArgumentException e) {
            warn(e.getMessage());
            return;
        }

        // Immutable snapshots: the worker never sees the live model.
        List<Edge> edges = model.edgeSnapshot();
        int[] startColors = model.colorSnapshot();

        stopRequested = false;
        setRunning(true);
        outcomeLabel.setText("Annealing...");
        new Solver(new SimulatedAnnealing(parameters, new Random()), edges, startColors).execute();
    }

    private Parameters readParameters() {
        double temperature = Double.parseDouble(temperatureField.getText().trim());
        double rate = Double.parseDouble(rateField.getText().trim());
        // Parameters validates ranges itself, so the rules live in one place.
        return new Parameters(temperature, rate, selectedSchedule());
    }

    private void requestStop() {
        stopRequested = true;
        stopButton.setEnabled(false);
    }

    /** Runs the search off the EDT and streams progress back onto it. */
    private final class Solver extends SwingWorker<Result, Progress> {

        private final SimulatedAnnealing annealer;
        private final List<Edge> edges;
        private final int[] startColors;

        Solver(SimulatedAnnealing annealer, List<Edge> edges, int[] startColors) {
            this.annealer = annealer;
            this.edges = edges;
            this.startColors = startColors;
        }

        @Override
        protected Result doInBackground() throws InterruptedException {
            return annealer.run(edges, startColors, progress -> {
                publish(progress);
                int delay = delayMillis;
                if (delay > 0) {
                    Thread.sleep(delay);
                }
                return !stopRequested;
            });
        }

        @Override
        protected void process(List<Progress> chunks) {
            // Only the newest frame matters; intermediate ones are already stale.
            Progress latest = chunks.get(chunks.size() - 1);
            model.applyColors(latest.colors());
            showProgress(latest);
            canvas.repaint();
        }

        @Override
        protected void done() {
            try {
                Result result = get();
                model.applyColors(result.colors());
                // Show the energy of the coloring actually on screen -- the best one, not the
                // last one tried.
                energyLabel.setText("Energy: " + result.bestEnergy());
                bestEnergyLabel.setText("Best: " + result.bestEnergy());
                iterationLabel.setText("Iteration: " + result.iterations()
                        + " / " + SimulatedAnnealing.MAX_ITERATIONS);
                outcomeLabel.setText(describe(result));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                outcomeLabel.setText("Interrupted.");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                outcomeLabel.setText("Failed: " + cause);
                warn("The solver failed: " + cause);
            } finally {
                setRunning(false);
                canvas.repaint();
            }
        }
    }

    private static String describe(Result result) {
        if (result.solved()) {
            return "Solved - a valid coloring in " + result.iterations() + " iterations.";
        }
        if (result.stopped()) {
            return "Stopped - best coloring found leaves " + conflicts(result.bestEnergy()) + ".";
        }
        return "Finished - best coloring found leaves " + conflicts(result.bestEnergy()) + ".";
    }

    private static String conflicts(int energy) {
        return energy == 1 ? "1 conflicting edge" : energy + " conflicting edges";
    }

    // ---------------------------------------------------------------- status + enablement

    private void setRunning(boolean isRunning) {
        running = isRunning;
        startButton.setEnabled(!isRunning);
        clearButton.setEnabled(!isRunning);
        temperatureField.setEnabled(!isRunning);
        scheduleCombo.setEnabled(!isRunning);
        rateField.setEnabled(!isRunning);
        stopButton.setEnabled(isRunning);
        canvas.setCursor(Cursor.getPredefinedCursor(
                isRunning ? Cursor.WAIT_CURSOR : Cursor.CROSSHAIR_CURSOR));
    }

    private void showProgress(Progress progress) {
        iterationLabel.setText("Iteration: " + progress.iteration()
                + " / " + SimulatedAnnealing.MAX_ITERATIONS);
        energyLabel.setText("Energy: " + progress.energy());
        bestEnergyLabel.setText("Best: " + progress.bestEnergy());
        temperatureLabel.setText("Temp: " + format(progress.temperature()));
    }

    private void updateEnergyDisplay() {
        int energy = model.energy();
        energyLabel.setText("Energy: " + energy);
        bestEnergyLabel.setText("Best: " + energy);
    }

    private void resetStatus() {
        iterationLabel.setText("Iteration: 0 / " + SimulatedAnnealing.MAX_ITERATIONS);
        energyLabel.setText("Energy: 0");
        bestEnergyLabel.setText("Best: 0");
        temperatureLabel.setText("Temp: -");
        outcomeLabel.setText(" ");
    }

    private void onScheduleChanged() {
        Schedule schedule = selectedSchedule();
        // The second parameter means something different per schedule, so relabel it and reset it
        // to that schedule's default rather than silently reinterpreting the old number.
        rateLabel.setText(schedule.rateLabel());
        rateField.setText(format(schedule.defaultRate()));
        rateField.setToolTipText(schedule.description());
        rateLabel.setToolTipText(schedule.description());
        scheduleCombo.setToolTipText(schedule.description());
    }

    private Schedule selectedSchedule() {
        return (Schedule) scheduleCombo.getSelectedItem();
    }

    private void warn(String message) {
        JOptionPane.showMessageDialog(this, message, "ChromaSA", JOptionPane.WARNING_MESSAGE);
    }

    /** Four significant figures, without the trailing zeros that make a text field look noisy. */
    private static String format(double value) {
        String text = String.format(Locale.ROOT, "%.4g", value);
        if (text.contains(".") && !text.contains("e")) {
            text = text.replaceAll("0++$", "").replaceAll("\\.$", "");
        }
        return text;
    }

    // ---------------------------------------------------------------- layout

    private JPanel buildSouthPanel() {
        JPanel south = new JPanel(new BorderLayout());
        south.setBackground(PANEL_BACKGROUND);
        south.add(buildControlPanel(), BorderLayout.CENTER);
        south.add(buildStatusBar(), BorderLayout.SOUTH);
        return south;
    }

    private JPanel buildControlPanel() {
        JPanel parameters = group("Parameters");
        parameters.add(new JLabel("Initial Temp:"));
        parameters.add(temperatureField);
        parameters.add(rateLabel);
        parameters.add(rateField);
        parameters.add(new JLabel("Cooling:"));
        parameters.add(scheduleCombo);

        speedSlider.setInverted(true); // drag right for a faster animation
        speedSlider.setPreferredSize(new Dimension(110, 24));
        speedSlider.setBackground(PANEL_BACKGROUND);
        speedSlider.setToolTipText("Delay between iterations, in milliseconds");
        JPanel actions = group("Run");
        actions.add(new JLabel("Speed:"));
        actions.add(speedSlider);
        actions.add(Box.createHorizontalStrut(6));
        actions.add(startButton);
        actions.add(stopButton);
        actions.add(clearButton);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        controls.setBackground(PANEL_BACKGROUND);
        controls.add(parameters);
        controls.add(actions);

        for (JComponent field : new JComponent[] {temperatureField, rateField, scheduleCombo}) {
            field.setFont(LABEL_FONT);
        }
        onScheduleChanged();
        return controls;
    }

    private JPanel group(String title) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        panel.setBackground(PANEL_BACKGROUND);
        panel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(214, 219, 226)), title));
        return panel;
    }

    private JPanel buildStatusBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 5));
        bar.setBackground(new Color(233, 238, 245));
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(214, 219, 226)));
        bar.add(iterationLabel);
        bar.add(energyLabel);
        bar.add(bestEnergyLabel);
        bar.add(temperatureLabel);
        bar.add(outcomeLabel);
        return bar;
    }

    /**
     * @param widthTemplate the widest string this label will ever hold, used to pin its width so
     *                      the status bar does not reflow as values change; {@code null} to let
     *                      the label size itself
     */
    private static JLabel statusLabel(String widthTemplate) {
        JLabel label = new JLabel(widthTemplate == null ? " " : widthTemplate);
        label.setFont(STATUS_FONT);
        label.setForeground(new Color(52, 58, 68));
        if (widthTemplate != null) {
            // Let Swing measure the template itself: the same code path that lays the label out
            // later, so it stays right under any font or display scaling.
            Dimension size = label.getPreferredSize();
            size.width += 4;
            label.setPreferredSize(size);
            label.setText(" ");
        }
        return label;
    }

    private static JTextField styledField(String text, int columns) {
        JTextField field = new JTextField(text, columns);
        field.setHorizontalAlignment(JTextField.CENTER);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(190, 196, 204)),
                BorderFactory.createEmptyBorder(2, 4, 2, 4)));
        return field;
    }

    private static JButton styledButton(String text, Color background) {
        JButton button = new JButton(text);
        button.setBackground(background);
        button.setForeground(Color.WHITE);
        // Without these two the system look-and-feel paints its own background and the color
        // above is silently ignored.
        button.setOpaque(true);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setFont(new Font("SansSerif", Font.BOLD, 12));
        button.setBorder(BorderFactory.createEmptyBorder(6, 14, 6, 14));
        return button;
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // The cross-platform look and feel is a fine fallback.
            }
            new ChromaSA().setVisible(true);
        });
    }
}
