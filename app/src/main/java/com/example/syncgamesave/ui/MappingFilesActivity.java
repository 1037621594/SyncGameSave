package com.example.syncgamesave.ui;

import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.example.syncgamesave.model.FileComparison;
import com.example.syncgamesave.sync.SyncEngine;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Per-mapping file list: shows whether local and cloud copies match and transfers a single file. */
public class MappingFilesActivity extends AppCompatActivity {
    public static final String MAPPING_ID = "mapping_id";
    private MappingFilesModel model;
    private LinearLayout body;
    private TextView status;
    private String progressText = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        model = new ViewModelProvider(this).get(MappingFilesModel.class);
        body = Ui.screen(this, "文件列表");
        model.state().observe(this, this::render);
        model.progress().observe(this, text -> {
            progressText = text == null ? "" : text;
            showStatus();
        });
        model.initialize(getIntent().getStringExtra(MAPPING_ID));
    }

    private void render(MappingFilesModel.State state) {
        body.removeAllViews();
        status = null;
        Ui.text(body, (state.getMappingName().isEmpty() ? "当前映射" : state.getMappingName())
                + "\n远端目录：" + (state.getRemotePrefix().isEmpty() ? "（根目录）" : state.getRemotePrefix())
                + "\n列出映射范围内的全部文件并比较内容；可对单个文件上传，或用云端文件更新本地。", 14);
        Button refresh = Ui.button(body, "刷新列表", model::refresh);
        refresh.setEnabled(!state.isLoading());
        status = Ui.text(body, "", 14);
        if (!state.getError().isEmpty()) Ui.text(body, state.getError(), 15);
        if (state.isLoaded() && state.getFiles().isEmpty()) Ui.text(body, "此映射范围内没有文件。", 15);
        for (FileComparison row : state.getFiles()) addRow(row, state.isLoading());
        showStatus();
    }

    private void showStatus() {
        MappingFilesModel.State state = model.state().getValue();
        if (status == null || state == null) return;
        status.setText(state.isLoading() && !progressText.isEmpty() ? progressText : state.getMessage());
    }

    private void addRow(FileComparison row, boolean loading) {
        MaterialCardView card = new MaterialCardView(this);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.bottomMargin = Ui.dp(this, 12);
        body.addView(card, cardParams);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Ui.dp(this, 12);
        content.setPadding(padding, padding, padding, padding);
        card.addView(content, new LinearLayout.LayoutParams(-1, -2));
        Ui.text(content, row.getPath(), 16);
        StringBuilder detail = new StringBuilder("状态：").append(row.getStatus());
        detail.append("\n本地：").append(row.isLocalExists()
                ? Ui.time(row.getLocalModified()) + "，" + S3FileAdapter.formatSize(row.getLocalSize()) : "不存在");
        detail.append("\n云端：").append(row.isRemoteExists()
                ? Ui.time(row.getRemoteModified()) + "，" + S3FileAdapter.formatSize(row.getRemoteSize()) : "不存在");
        if (row.getError() != null && !row.getError().isEmpty()) detail.append("\n").append(row.getError());
        Ui.text(content, detail.toString(), 13);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        content.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        Button upload = rowButton(actions, "上传到云端", () -> confirmUpload(row));
        upload.setEnabled(!loading && row.isLocalExists());
        Button update = rowButton(actions, "从云端更新", () -> confirmDownload(row));
        update.setEnabled(!loading && row.isRemoteExists());
    }

    private Button rowButton(LinearLayout parent, String label, Runnable action) {
        Button button = Ui.button(parent, label, action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMargins(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
        button.setLayoutParams(params);
        return button;
    }

    private void confirmUpload(FileComparison row) {
        if (!row.isRemoteExists() || row.isIdentical()) { model.upload(row.getPath()); return; }
        new MaterialAlertDialogBuilder(this).setTitle("覆盖云端文件？")
                .setMessage(detail(row) + "\n\n继续将用本地文件覆盖云端文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("覆盖云端", (dialog, which) -> model.upload(row.getPath())).show();
    }

    private void confirmDownload(FileComparison row) {
        if (!row.isLocalExists() || row.isIdentical()
                || SyncEngine.STATUS_REMOTE_NEWER.equals(row.getStatus())) {
            model.download(row.getPath(), true);
            return;
        }
        new MaterialAlertDialogBuilder(this).setTitle("覆盖本地存档？")
                .setMessage(detail(row) + "\n\n继续将用云端文件覆盖本地存档，原件会先备份。")
                .setNegativeButton("取消", null)
                .setPositiveButton("覆盖本地", (dialog, which) -> model.download(row.getPath(), true)).show();
    }

    private String detail(FileComparison row) {
        return "文件：" + row.getPath() + "\n状态：" + row.getStatus()
                + "\n本地：" + (row.isLocalExists() ? Ui.time(row.getLocalModified()) : "不存在")
                + "\n云端：" + (row.isRemoteExists() ? Ui.time(row.getRemoteModified()) : "不存在");
    }
}
