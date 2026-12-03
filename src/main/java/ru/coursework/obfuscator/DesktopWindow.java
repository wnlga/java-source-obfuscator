package ru.coursework.obfuscator;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;

final class DesktopWindow extends JFrame {
    private final JTextField input = new JTextField(32);
    private final JTextField output = new JTextField(32);
    private final JButton diagnostics = new JButton("Открыть предупреждения");
    private Path warningFile;
    private final JButton start = new JButton("Обработать");
    private final JTextArea status = new JTextArea(4, 45);

    DesktopWindow() {
        super("Обфускатор Java");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        Color ink = new Color(28, 48, 62);
        JPanel header = new JPanel(new BorderLayout(0, 5));
        header.setBackground(ink);
        header.setBorder(BorderFactory.createEmptyBorder(18, 24, 18, 24));
        JLabel title = new JLabel("Обфускатор Java");
        title.setFont(new Font("Segoe UI", Font.BOLD, 25));
        title.setForeground(Color.WHITE);
        header.add(title);
        JLabel subtitle = new JLabel("Переименование классов, методов и переменных проекта");
        subtitle.setForeground(new Color(201, 224, 225));
        header.add(subtitle, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridLayout(2, 1, 0, 16));
        form.setBackground(Color.WHITE);
        form.setBorder(BorderFactory.createEmptyBorder(18, 24, 18, 24));
        form.add(row("Исходный код", input, false));
        form.add(row("Папка результата", output, true));
        add(form, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(14, 8));
        footer.setBorder(BorderFactory.createEmptyBorder(12, 24, 14, 24));
        footer.setBackground(new Color(237, 244, 244));
        status.setEditable(false);
        status.setOpaque(false);
        status.setFont(new Font("Segoe UI", Font.PLAIN, 14));
        status.setLineWrap(true);
        status.setWrapStyleWord(true);
        status.setText("Выберите папку с файлами .java и место для результата.");
        footer.add(status);
        start.setFont(new Font("Segoe UI", Font.BOLD, 15));
        start.setForeground(Color.WHITE);
        start.setBackground(new Color(0, 100, 95));
        start.setOpaque(true);
        start.setBorder(BorderFactory.createEmptyBorder(12, 20, 12, 20));
        JPanel action = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        action.setOpaque(false);
        diagnostics.setVisible(false);
        diagnostics.addActionListener(e -> {
            try { Desktop.getDesktop().open(warningFile.toFile()); }
            catch (Exception error) { status.setText("Откройте файл: " + warningFile); }
        });
        action.add(diagnostics);
        action.add(start);
        footer.add(action, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        start.addActionListener(e -> runJob());
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(null);
    }

    private JPanel row(String label, JTextField field, boolean destination) {
        JPanel panel = new JPanel(new BorderLayout(8, 0));
        JButton browse = new JButton("Обзор…");
        panel.setOpaque(false);
        JLabel caption = new JLabel(label);
        caption.setFont(new Font("Segoe UI", Font.BOLD, 16));
        caption.setLabelFor(field);
        panel.add(caption, BorderLayout.NORTH);
        field.setFont(new Font("Segoe UI", Font.PLAIN, 15));
        field.setMargin(new Insets(6, 8, 6, 8));
        panel.add(new JLabel(destination ? "Выберите родительский каталог. Новое имя можно изменить."
                : "Выберите файл .java или корневую папку исходников."), BorderLayout.SOUTH);
        panel.add(field);
        panel.add(browse, BorderLayout.EAST);
        browse.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(destination ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_AND_DIRECTORIES);
            chooser.setDialogTitle(destination ? "Выберите родительскую папку для результата" : label);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                Path chosen = chooser.getSelectedFile().toPath();
                field.setText((destination ? chosen.resolve("obfuscated-result") : chosen).toString());
            }
        });
        return panel;
    }

    private void runJob() {
        status.setForeground(new Color(28, 48, 62));
        if (input.getText().isBlank() || output.getText().isBlank()) {
            status.setText("Укажите обе папки.");
            return;
        }
        diagnostics.setVisible(false);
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
                    if (!result.warnings().isEmpty()) {
                        warningFile = result.mappingFile().resolveSibling("warnings.txt");
                        status.setText("Требуется проверка: " + warningFile);
                        diagnostics.setVisible(true);
                        return;
                    }
                    status.setText("Готово. " + result.obfuscatedDirectory()
                            + "\nПредупреждений: " + result.warnings().size());
                } catch (ExecutionException ex) {
                    status.setForeground(new Color(146, 44, 32));
                    status.setText("Ошибка: " + ex.getCause().getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    status.setText("Обработка прервана.");
                }
            }
        }.execute();
    }
}
