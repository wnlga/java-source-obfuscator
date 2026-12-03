package ru.coursework.obfuscator;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;

final class DesktopWindow extends JFrame {
    private final JTextField input = new JTextField(32);
    private final JTextField output = new JTextField(32);
    private final JButton start = new JButton("Обработать");
    private final JTextArea status = new JTextArea(4, 45);

    DesktopWindow() {
        super("Обфускатор Java");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        JPanel form = new JPanel(new GridLayout(0, 1, 0, 6));
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        form.add(row("Папка исходников", input, false));
        form.add(row("Новая папка результата", output, true));
        form.add(start);
        status.setEditable(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        form.add(new JScrollPane(status));
        add(form);
        start.addActionListener(e -> runJob());
        pack();
        setLocationRelativeTo(null);
    }

    private JPanel row(String label, JTextField field, boolean destination) {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        JButton browse = new JButton("Обзор…");
        panel.add(new JLabel(label), BorderLayout.NORTH);
        panel.add(field);
        panel.add(browse, BorderLayout.EAST);
        browse.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle(destination ? "Выберите родительскую папку для результата" : label);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                Path chosen = chooser.getSelectedFile().toPath();
                field.setText((destination ? chosen.resolve("obfuscated-result") : chosen).toString());
            }
        });
        return panel;
    }

    private void runJob() {
        if (input.getText().isBlank() || output.getText().isBlank()) {
            status.setText("Укажите обе папки.");
            return;
        }
        String source = input.getText().strip();
        String target = output.getText().strip();
        start.setEnabled(false);
        status.setText("Обработка…");
        new SwingWorker<ObfuscationResult, Void>() {
            protected ObfuscationResult doInBackground() throws Exception {
                return new Obfuscator().obfuscate(Path.of(source), Path.of(target));
            }
            protected void done() {
                start.setEnabled(true);
                try {
                    var result = get();
                    status.setText("Готово. " + result.obfuscatedDirectory()
                            + "\nПредупреждений: " + result.warnings().size());
                } catch (ExecutionException ex) {
                    status.setText("Ошибка: " + ex.getCause().getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    status.setText("Обработка прервана.");
                }
            }
        }.execute();
    }
}
