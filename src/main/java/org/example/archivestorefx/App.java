package org.example.archivestorefx;

import javafx.application.Application;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.example.archivestore.archive.ZipArchiver;
import org.example.archivestore.db.*;
import org.example.archivestore.domain.StoredItem;
import org.example.archivestore.service.StorageService;

import java.sql.Connection;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class App extends Application {

    private Connection conn;
    private ItemRepository repo;
    private WorkspaceRepository workspaceRepo;
    private StorageService storage;

    private final ListView<WorkspaceRepository.Workspace> workspaceList = new ListView<>();
    private final TableView<StoredItem> table = new TableView<>();
    private final TextField searchField = new TextField();

    // ===== описание =====
    private final TextArea descArea = new TextArea();
    private final Button editDescBtn = new Button("Редактировать");
    private final Button saveDescBtn = new Button("Сохранить");
    private final Button cancelDescBtn = new Button("Отмена");

    private String lastLoadedDesc = "";   // что было в БД (или "")
    private boolean editing = false;
    private boolean dirty = false;

    // заголовок панели описания (чтобы показать * если есть несохранённые)
    private final TitledPane descPane = new TitledPane();

    private String currentWorkspaceId = Schema.DEFAULT_WORKSPACE_ID;

    private static final DateTimeFormatter DT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    @Override
    public void start(Stage stage) throws Exception {
        conn = Db.connect();
        Schema.init(conn);

        repo = new ItemRepository(conn);
        workspaceRepo = new WorkspaceRepository(conn);
        storage = new StorageService(repo, new ZipArchiver());

        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));

        root.setLeft(buildWorkspacePanel());
        root.setCenter(buildCenter());
        root.setRight(buildRightPanel());

        refreshWorkspaces();
        refreshTable();

        stage.setTitle("ArchiveStore");
        stage.setScene(new Scene(root, 1350, 800));
        stage.show();
    }

    private VBox buildWorkspacePanel() {
        workspaceList.setPrefWidth(230);
        workspaceList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(WorkspaceRepository.Workspace w, boolean empty) {
                super.updateItem(w, empty);
                setText(empty || w == null ? null : w.name());
            }
        });

        workspaceList.getSelectionModel().selectedItemProperty().addListener((obs, old, w) -> {
            if (w != null) {
                // если есть несохранённые правки описания — спросим
                if (!confirmLoseUnsavedIfNeeded()) {
                    // откат выбора назад
                    if (old != null) workspaceList.getSelectionModel().select(old);
                    return;
                }
                currentWorkspaceId = w.id();
                refreshTable();
            }
        });

        Button add = new Button("+");
        add.setOnAction(e -> {
            TextInputDialog d = new TextInputDialog();
            d.setHeaderText("Новая таблица");
            d.showAndWait().ifPresent(name -> {
                workspaceRepo.create(name);
                refreshWorkspaces();
            });
        });

        Button del = new Button("–");
        del.setOnAction(e -> {
            var w = workspaceList.getSelectionModel().getSelectedItem();
            if (w == null) return;
            workspaceRepo.delete(w.id());
            refreshWorkspaces();
        });

        HBox buttons = new HBox(5, add, del);
        VBox box = new VBox(10, new Label("Таблицы"), workspaceList, buttons);
        box.setPadding(new Insets(0, 10, 0, 0));
        return box;
    }

    private VBox buildCenter() {
        searchField.setPromptText("Поиск...");
        searchField.textProperty().addListener((o, a, b) -> refreshTable());

        var colName = new TableColumn<StoredItem, String>("Имя");
        colName.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().originalName()));

        var colDate = new TableColumn<StoredItem, String>("Добавлено");
        colDate.setCellValueFactory(c -> new SimpleStringProperty(DT.format(c.getValue().addedAt())));

        table.getColumns().addAll(colName, colDate);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);

        // ===== описание + кнопки =====
        descArea.setEditable(false);
        descArea.setWrapText(true);
        descArea.setPromptText("Описание выбранного файла появится здесь...");
        descArea.setPrefRowCount(5);

        // следим за изменениями (dirty)
        descArea.textProperty().addListener((obs, old, now) -> {
            if (!editing) return;
            String cur = (now == null) ? "" : now;
            dirty = !cur.equals(lastLoadedDesc);
            updateDescPaneTitle();
            saveDescBtn.setDisable(!dirty);
        });

        editDescBtn.setOnAction(e -> startEditDescription());
        saveDescBtn.setOnAction(e -> saveDescription());
        cancelDescBtn.setOnAction(e -> cancelEdit());

        saveDescBtn.setDisable(true);
        cancelDescBtn.setDisable(true);

        HBox descButtons = new HBox(8, editDescBtn, saveDescBtn, cancelDescBtn);
        VBox descBox = new VBox(6, descArea, descButtons);

        descPane.setText("Описание");
        descPane.setContent(descBox);
        descPane.setCollapsible(false);

        // при выборе строки — грузим описание
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, item) -> {
            // если есть несохранённые изменения — спросим
            if (!confirmLoseUnsavedIfNeeded()) {
                // вернём выбор обратно
                if (old != null) table.getSelectionModel().select(old);
                return;
            }
            loadDescriptionFromItem(item);
        });

        return new VBox(10, searchField, table, descPane);
    }

    private VBox buildRightPanel() {
        Button addFile = new Button("Добавить файл");
        Button addDir = new Button("Добавить папку");
        Button export = new Button("Выгрузить");
        Button move = new Button("Перенести в таблицу…");
        Button delete = new Button("Удалить");

        addFile.setOnAction(e -> onAddFile());
        addDir.setOnAction(e -> onAddDir());
        export.setOnAction(e -> onExport());
        move.setOnAction(e -> onMoveToWorkspace());
        delete.setOnAction(e -> onDelete());

        VBox box = new VBox(10, addFile, addDir, export, move, delete);
        box.setPadding(new Insets(0, 0, 0, 10));
        box.setPrefWidth(240);
        return box;
    }

    private void refreshWorkspaces() {
        workspaceList.setItems(FXCollections.observableArrayList(workspaceRepo.list()));
        workspaceList.getSelectionModel().selectFirst();
    }

    private void refreshTable() {
        String q = searchField.getText();
        List<StoredItem> items = repo.searchInWorkspace(currentWorkspaceId, q, null, null, null, "date_desc");
        table.setItems(FXCollections.observableArrayList(items));
        loadDescriptionFromItem(null);
    }

    // ===== Описание: загрузка/режимы =====

    private void loadDescriptionFromItem(StoredItem item) {
        stopEditMode();

        if (item == null) {
            lastLoadedDesc = "";
            descArea.setText("");
            updateDescPaneTitle();
            return;
        }

        String d = item.description();
        lastLoadedDesc = (d == null) ? "" : d;
        descArea.setText(lastLoadedDesc.isBlank() ? "(нет описания)" : lastLoadedDesc);
        updateDescPaneTitle();
    }

    private void startEditDescription() {
        var item = table.getSelectionModel().getSelectedItem();
        if (item == null) return;

        editing = true;
        dirty = false;

        // если было "(нет описания)" — сделаем пусто
        if ("(нет описания)".equals(descArea.getText())) descArea.setText("");

        descArea.setEditable(true);
        descArea.requestFocus();

        editDescBtn.setDisable(true);
        saveDescBtn.setDisable(true); // станет активной если dirty=true
        cancelDescBtn.setDisable(false);

        updateDescPaneTitle();
    }

    private void cancelEdit() {
        // просто возвращаем что было
        descArea.setText(lastLoadedDesc.isBlank() ? "(нет описания)" : lastLoadedDesc);
        stopEditMode();
    }

    private void saveDescription() {
        var item = table.getSelectionModel().getSelectedItem();
        if (item == null) return;

        String newDesc = descArea.getText();
        if (newDesc != null) newDesc = newDesc.trim();
        if (newDesc != null && newDesc.isBlank()) newDesc = null;

        try {
            repo.updateDescription(item.id(), newDesc);

            // обновим локальное состояние
            lastLoadedDesc = (newDesc == null) ? "" : newDesc;
            descArea.setText(lastLoadedDesc.isBlank() ? "(нет описания)" : lastLoadedDesc);

            stopEditMode();

            // обновим таблицу, сохранив выбор
            var id = item.id();
            refreshTable();
            reselectById(id);

        } catch (Exception ex) {
            ex.printStackTrace();
            showError("Ошибка сохранения описания", ex.getMessage());
        }
    }

    private void stopEditMode() {
        editing = false;
        dirty = false;

        descArea.setEditable(false);

        editDescBtn.setDisable(false);
        saveDescBtn.setDisable(true);
        cancelDescBtn.setDisable(true);

        updateDescPaneTitle();
    }

    private void updateDescPaneTitle() {
        // звездочка только когда редактируем и есть несохранённые правки
        descPane.setText(dirty ? "Описание *" : "Описание");
    }

    private boolean confirmLoseUnsavedIfNeeded() {
        if (!editing || !dirty) return true;

        Alert a = new Alert(Alert.AlertType.CONFIRMATION);
        a.setHeaderText("Есть несохранённые изменения");
        a.setContentText("Отменить изменения?");
        ButtonType lose = new ButtonType("Отменить изменения", ButtonBar.ButtonData.OK_DONE);
        ButtonType stay = new ButtonType("Остаться", ButtonBar.ButtonData.CANCEL_CLOSE);
        a.getButtonTypes().setAll(lose, stay);

        var res = a.showAndWait().orElse(stay);
        if (res == lose) {
            cancelEdit();
            return true;
        }
        return false;
    }

    private void reselectById(java.util.UUID id) {
        for (StoredItem it : table.getItems()) {
            if (it.id().equals(id)) {
                table.getSelectionModel().select(it);
                table.scrollTo(it);
                return;
            }
        }
    }

    // ===== Перенос между таблицами =====

    private void onMoveToWorkspace() {
        var item = table.getSelectionModel().getSelectedItem();
        if (item == null) return;

        var all = workspaceRepo.list();
        if (all.isEmpty()) return;

        // список вариантов кроме текущей таблицы
        List<WorkspaceRepository.Workspace> targets = all.stream()
                .filter(w -> !w.id().equals(currentWorkspaceId))
                .toList();

        if (targets.isEmpty()) {
            showInfo("Перенос невозможен", "Нет другой таблицы для переноса.");
            return;
        }

        ChoiceDialog<WorkspaceRepository.Workspace> dialog = new ChoiceDialog<>(targets.get(0), targets);
        dialog.setHeaderText("Перенести в таблицу");
        dialog.setContentText("Выбери таблицу:");


        dialog.showAndWait().ifPresent(target -> {
            try {
                repo.moveToWorkspace(item.id(), target.id());
                refreshTable(); // текущая таблица обновится (элемент исчезнет)
                showInfo("Готово", "Перенесено в: " + target.name());
            } catch (Exception ex) {
                ex.printStackTrace();
                showError("Ошибка переноса", ex.getMessage());
            }
        });
    }

    // ===== actions =====

    private void onAddFile() {
        FileChooser fc = new FileChooser();
        var f = fc.showOpenDialog(table.getScene().getWindow());
        if (f == null) return;

        TextInputDialog descDialog = new TextInputDialog();
        descDialog.setHeaderText("Описание файла (необязательно)");
        descDialog.setContentText("Описание:");
        String desc = descDialog.showAndWait().orElse(null);

        try {
            storage.add(f.toPath(), desc, java.util.Set.of(), java.util.Set.of(), currentWorkspaceId);
            refreshTable();
        } catch (Exception ex) {
            ex.printStackTrace();
            showError("Ошибка добавления файла", ex.getMessage());
        }
    }

    private void onAddDir() {
        DirectoryChooser dc = new DirectoryChooser();
        var d = dc.showDialog(table.getScene().getWindow());
        if (d == null) return;

        TextInputDialog descDialog = new TextInputDialog();
        descDialog.setHeaderText("Описание папки (необязательно)");
        descDialog.setContentText("Описание:");
        String desc = descDialog.showAndWait().orElse(null);

        try {
            storage.addDir(d.toPath(), desc, java.util.Set.of(), java.util.Set.of(), currentWorkspaceId);
            refreshTable();
        } catch (Exception ex) {
            ex.printStackTrace();
            showError("Ошибка добавления папки", ex.getMessage());
        }
    }

    private void onExport() {
        var item = table.getSelectionModel().getSelectedItem();
        if (item == null) return;

        DirectoryChooser dc = new DirectoryChooser();
        var d = dc.showDialog(table.getScene().getWindow());
        if (d == null) return;

        try {
            storage.exportTo(item.id(), d.toPath());
        } catch (Exception ex) {
            ex.printStackTrace();
            showError("Ошибка выгрузки", ex.getMessage());
        }
    }

    private void onDelete() {
        var item = table.getSelectionModel().getSelectedItem();
        if (item == null) return;

        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setHeaderText("Удалить?");
        confirm.setContentText("Удалить: " + item.originalName());
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;

        try {
            storage.delete(item.id());
            refreshTable();
        } catch (Exception ex) {
            ex.printStackTrace();
            showError("Ошибка удаления", ex.getMessage());
        }
    }

    private void showError(String title, String msg) {
        Alert a = new Alert(Alert.AlertType.ERROR);
        a.setTitle(title);
        a.setHeaderText(title);
        a.setContentText(msg == null ? "(нет текста ошибки)" : msg);
        a.showAndWait();
    }

    private void showInfo(String title, String msg) {
        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.setTitle(title);
        a.setHeaderText(title);
        a.setContentText(msg == null ? "" : msg);
        a.showAndWait();
    }

    @Override
    public void stop() throws Exception {
        conn.close();
    }

    public static void main(String[] args) {
        launch(args);
    }
}