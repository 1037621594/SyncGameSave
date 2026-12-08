package com.example.syncgamesave.ui;

import android.app.Application;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.example.syncgamesave.SyncApplication;
import com.example.syncgamesave.model.FileComparison;
import com.example.syncgamesave.model.PathMapping;
import com.example.syncgamesave.model.SyncResult;
import com.example.syncgamesave.storage.TreeFiles;
import com.example.syncgamesave.sync.CancellationToken;
import com.example.syncgamesave.sync.SyncEngine;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Per-mapping file list: compares local and cloud files and transfers a single file on request. */
public class MappingFilesModel extends AndroidViewModel {
    @Data
    @NoArgsConstructor
    public static class State {
        private String mappingName = "";
        private String remotePrefix = "";
        private List<FileComparison> files = new ArrayList<>();
        private String message = "";
        private String error = "";
        private boolean loading;
        private boolean loaded;
    }

    private final SyncApplication app;
    private final MutableLiveData<State> state = new MutableLiveData<>(new State());
    private final MutableLiveData<String> progress = new MutableLiveData<>("");
    private String mappingId;
    private CancellationToken activeToken;
    private boolean initialized;
    private boolean cleared;

    public MappingFilesModel(Application application) {
        super(application);
        app = (SyncApplication) application;
    }

    public LiveData<State> state() { return state; }

    /** Progress text from the worker thread; kept separate so it never races with State updates. */
    public LiveData<String> progress() { return progress; }

    public void initialize(String id) {
        if (initialized) return;
        initialized = true;
        mappingId = id;
        load("");
    }

    public void refresh() { load(""); }

    public void upload(String path) { transfer(path, true, false); }

    public void download(String path, boolean confirmed) { transfer(path, false, confirmed); }

    private void load(String keptMessage) {
        State current = state.getValue();
        if (current.isLoading() || cleared) return;
        if (app.controller().isBusy()) { report("有任务正在处理，请完成后刷新列表"); return; }
        current.setLoading(true);
        current.setLoaded(false);
        current.setError("");
        current.setMessage("正在核对本地与云端文件……");
        state.setValue(current);
        activeToken = new CancellationToken();
        boolean started = app.controller().runStorageTask(activeToken, (client, token) -> {
            PathMapping mapping = mapping();
            SyncEngine engine = new SyncEngine(app.repository(), new TreeFiles(app), client, token,
                    (message, done, total) -> progress.postValue(message),
                    (path, localTime, remoteTime, reason, t) -> true);
            return engine.compare(mapping);
        }, (rows, error) -> {
            activeToken = null;
            if (cleared) return;
            current.setLoading(false);
            describeMapping(current);
            if (error != null) {
                current.setMessage("");
                current.setError("读取失败：" + SyncEngine.message(error));
            } else {
                current.getFiles().clear();
                current.getFiles().addAll(rows);
                current.setLoaded(true);
                current.setMessage(keptMessage);
                current.setError("");
            }
            state.setValue(current);
        });
        if (!started) {
            activeToken = null;
            current.setLoading(false);
            report("有任务正在处理，请完成后刷新列表");
        }
    }

    private void transfer(String path, boolean upload, boolean confirmed) {
        State current = state.getValue();
        if (current.isLoading() || cleared) return;
        if (app.controller().isBusy()) { report("有任务正在处理，请完成后再操作"); return; }
        current.setLoading(true);
        current.setError("");
        current.setMessage((upload ? "正在上传：" : "正在更新：") + path);
        state.setValue(current);
        activeToken = new CancellationToken();
        boolean started = app.controller().runStorageTask(activeToken, (client, token) -> {
            PathMapping mapping = mapping();
            SyncEngine engine = new SyncEngine(app.repository(), new TreeFiles(app), client, token,
                    (message, done, total) -> progress.postValue(message),
                    (p, localTime, remoteTime, reason, t) -> confirmed);
            return upload ? engine.uploadFile(mapping, path) : engine.downloadFile(mapping, path);
        }, (result, error) -> {
            activeToken = null;
            if (cleared) return;
            current.setLoading(false);
            // The mapping card may still show an outdated whole-run result.
            app.controller().clearHistory();
            load(outcome(path, upload, result, error));
        });
        if (!started) {
            activeToken = null;
            current.setLoading(false);
            report("有任务正在处理，请完成后再操作");
        }
    }

    private static String outcome(String path, boolean upload, SyncResult result, Exception error) {
        if (error != null) return "操作失败：" + SyncEngine.message(error);
        if (result.isCancelled()) return "操作已取消：" + path;
        if (result.getFailed() > 0)
            return "操作失败：" + (result.getMessages().isEmpty() ? path : result.getMessages().get(0));
        if (result.getSkipped() > 0) return "已跳过覆盖本地文件：" + path;
        return upload ? "已上传并覆盖云端文件：" + path : "已用云端文件更新本地：" + path;
    }

    private PathMapping mapping() throws IOException {
        for (PathMapping mapping : app.repository().mappings())
            if (mapping.getId().equals(mappingId)) return mapping;
        throw new IOException("映射不存在，请返回后重试");
    }

    /** Fills the header on the main thread; the worker only returns rows. */
    private void describeMapping(State current) {
        try {
            PathMapping mapping = mapping();
            current.setMappingName(mapping.getName());
            current.setRemotePrefix(mapping.getRemotePrefix());
        } catch (IOException ignored) { /* The worker already reported a missing mapping. */ }
    }

    private void report(String error) {
        State current = state.getValue();
        current.setError(error);
        current.setMessage("");
        state.setValue(current);
    }

    @Override protected void onCleared() {
        cleared = true;
        if (activeToken != null) activeToken.cancel();
        super.onCleared();
    }
}
