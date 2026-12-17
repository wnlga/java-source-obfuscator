package ru.coursework.obfuscator;

import javafx.application.Application;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.*;

import java.nio.file.Path;

/** Форма запуска анализа. */
public final class DesktopWindow extends Application {
    private final TextField input = new TextField();
    private final TextField output = new TextField();
    private final Button run = new Button("Обработать");
    private final Label status = new Label("Выберите исходники и укажите новую папку.");
    private final VBox form = new VBox(10);

    /** Показывает окно выбора исходников.
     * @param stage главное окно
     */
    @Override
    public void start(Stage stage) {
        Label title = new Label("Обфускатор Java");
        title.setStyle("-fx-text-fill:white;-fx-font-size:26;-fx-font-weight:bold;");
        StackPane header = new StackPane(title);
        header.setStyle("-fx-background-color:#15334a;-fx-padding:20;-fx-alignment:center-left;");
        setupForm(stage);
        status.setWrapText(true);
        status.setMinHeight(84);
        status.setMaxWidth(Double.MAX_VALUE);
        status.setPadding(new Insets(14, 24, 14, 24));
        VBox root = new VBox(header, form, status);
        root.setStyle("-fx-font:16px 'Segoe UI';-fx-background-color:#edf4f6;");
        stage.setScene(new Scene(root, 740, 410));
        stage.setTitle(title.getText());
        stage.setMinWidth(650);
        stage.setMinHeight(460);
        stage.show();
    }

    /** Связывает поля с кнопками запуска и выбора файла.
     * @param stage главное окно
     */
    private void setupForm(Stage stage) {
        Button file = new Button("Файл…");
        file.setOnAction(e -> chooseFile(stage));
        input.setPromptText("Файл .java или корень исходников");
        output.setPromptText("Новый каталог вне исходников");
        run.setStyle("-fx-background-color:#006c67;-fx-text-fill:white;-fx-font-weight:bold;-fx-padding:9 24;");
        run.setOnAction(e -> process());
        form.setStyle("-fx-background-color:white;-fx-padding:20 24;");
        form.getChildren().addAll(new Label("Исходный код"), row(stage, input, file),
                new Label("Папка результата"), row(stage, output), run);
    }

    /** Размещает поле и кнопки выбора пути.
     * @param stage главное окно
     * @param field поле выбора пути
     * @param extra дополнительные кнопки
     * @return строка формы
     */
    private HBox row(Stage stage, TextField field, Button... extra) {
        Button browse = new Button("Обзор…");
        browse.setOnAction(e -> {
            var directory = new DirectoryChooser().showDialog(stage);
            if (directory == null) return;
            Path path = directory.toPath();
            field.setText((field == output ? path.resolve("obfuscated-result") : path).toString());
        });
        HBox.setHgrow(field, Priority.ALWAYS);
        HBox line = new HBox(8, field, browse);
        line.getChildren().addAll(extra);
        return line;
    }

    /** Переносит путь выбранного Java-файла в форму.
     * @param stage главное окно
     */
    private void chooseFile(Stage stage) {
        FileChooser dialog = new FileChooser();
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("Java", "*.java"));
        var file = dialog.showOpenDialog(stage);
        if (file != null) input.setText(file.toString());
    }

    /** Проверяет ввод и запускает фоновое задание. */
    private void process() {
        String source = input.getText().strip();
        String target = output.getText().strip();
        if (source.isEmpty() || target.isEmpty()) {
            show("Заполните оба поля.", "#ab3024");
            return;
        }
        Task<ObfuscationResult> task = new Task<>() {
            /** Выполняет анализ вне потока интерфейса. */
            @Override
    /** Обрабатывает параметры командной строки и запускает преобразование.
     * @return код завершения от 0 до 3
     * @throws ObfuscationException если обработку нельзя завершить
     */
            protected ObfuscationResult call() throws ObfuscationException {
                return new Obfuscator().obfuscate(Path.of(source), Path.of(target));
            }
        };
        task.setOnSucceeded(e -> finish(task.getValue()));
        task.setOnFailed(e -> show("Ошибка: " + task.getException().getMessage()
                .replace(Path.of("").toAbsolutePath() + java.io.File.separator, ""), "#ab3024"));
        status.setText("Обработка…");
        form.setDisable(true);
        new Thread(task, "analysis").start();
    }

    /** Отображает число предупреждений и состав результата.
     * @param result итог анализа
     */
    private void finish(ObfuscationResult result) {
        int count = result.warnings().size();
        show((count == 0 ? "Готово." : "Требуется проверка. См. warnings.txt.")
                + " Предупреждений: " + count + "\nСохранены original, obfuscated и mapping.csv.",
                count == 0 ? "#00645d" : "#915008");
    }

    /** Возвращает управление форме и показывает сообщение.
     * @param message текст сообщения
     * @param color цвет текста
     */
    private void show(String message, String color) {
        form.setDisable(false);
        status.setStyle("-fx-text-fill:" + color);
        status.setText(message);
    }
}
