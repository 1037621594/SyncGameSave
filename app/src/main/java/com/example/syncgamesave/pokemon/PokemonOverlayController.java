package com.example.syncgamesave.pokemon;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.example.syncgamesave.ui.Ui;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Floating ball, region selection layer, long-press menu and result card. The host (a foreground service
 * or the accessibility service) supplies the window type and the screenshot source.
 */
public class PokemonOverlayController {
    private static final String PREFS = "pokemon_tool";
    /** Every region as "left,top,right,bottom" fractions, separated by ";". */
    private static final String KEY_REGIONS = "regions";
    /** Keys of the single region saved by earlier versions, still read so an existing region keeps working. */
    private static final String KEY_LEFT = "region_left";
    private static final String KEY_TOP = "region_top";
    private static final String KEY_RIGHT = "region_right";
    private static final String KEY_BOTTOM = "region_bottom";
    private static final String KEY_SCREEN_W = "screen_width";
    private static final String KEY_SCREEN_H = "screen_height";
    private static final String KEY_BROWSER_MODE = "last_action_browser";
    private static volatile boolean active;

    private final Context context;
    private final WindowManager windowManager;
    private final int windowType;
    private final FrameSource source;
    private final Runnable onExit;
    private final Handler main = new Handler(Looper.getMainLooper());
    private PokemonRecognizer recognizer;
    private PokemonMatcher matcher;
    private PokemonData data;
    private TextView ball;
    private WindowManager.LayoutParams ballParams;
    private ResultCardView card;
    private WindowManager.LayoutParams cardParams;
    private LinearLayout menu;
    /** Kept after the window is closed so the page and its history survive until the tool stops. */
    private GuideBrowserView browser;
    private WindowManager.LayoutParams browserParams;
    /** True when the last thing the user opened was the guide browser; a ball tap then opens it again instead of recognizing. */
    private boolean browserMode;
    /** Name of the Pokemon currently on the result card, used to prefill the guide search. */
    private String shownName;
    /** Pokemon the browser last searched for automatically, so reopening does not repeat the search. */
    private String guideName;
    /** Last selected regions as fractions of the screen, valid only for the screen size they were selected on. */
    private List<RectF> savedRegions = new ArrayList<>();
    private Point savedScreen;
    private View selection;
    private List<MatchCandidate> candidates = new ArrayList<>();
    /** Where each candidate came from, e.g. "区域2"; an empty list leaves the candidates unlabelled. */
    private List<String> candidateOrigins = new ArrayList<>();
    private boolean busy;
    private boolean started;
    private boolean destroyed;

    public PokemonOverlayController(Context context, int windowType, FrameSource source, Runnable onExit) {
        this.context = context;
        this.windowType = windowType;
        this.source = source;
        this.onExit = onExit;
        windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    public static boolean isActive() { return active; }

    public void start() throws IOException {
        data = PokemonRepository.load(context);
        matcher = new PokemonMatcher(data, PokemonAliasStore.load(context, data));
        recognizer = new PokemonRecognizer(matcher);
        loadRegions();
        browserMode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BROWSER_MODE, false);
        createBall();
        started = true;
        active = true;
        Toast.makeText(context, "宝可梦工具已启动：点击悬浮球重复上次操作（识别或攻略搜索），长按悬浮球打开菜单",
                Toast.LENGTH_LONG).show();
    }

    /** Safe to call on a controller whose start() failed part way. */
    public void stop() {
        destroyed = true;
        if (started) active = false;
        main.removeCallbacksAndMessages(null);
        removeSelection();
        removeMenu();
        removeCard();
        removeBrowser();
        if (browser != null) {
            browser.destroy();
            browser = null;
        }
        if (ball != null) {
            try { windowManager.removeView(ball); } catch (RuntimeException ignored) { }
            ball = null;
        }
        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }
    }

    public void onConfigurationChanged() {
        if (!started || destroyed) return;
        if (selection != null) cancelSelection();
        removeMenu();
        removeCard();
        removeBrowser();
        clampBall();
    }

    // ---- floating ball ----

    private void createBall() {
        TextView view = new TextView(context);
        view.setText("宝");
        view.setTextColor(Color.WHITE);
        view.setTextSize(18);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(0xCC3F7CE0);
        background.setStroke(dp(2), 0xCCFFFFFF);
        view.setBackground(background);
        Point size = ScreenCapture.realSize(windowManager);
        ballParams = overlayParams(dp(48), dp(48),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        ballParams.x = dp(8);
        ballParams.y = size.y / 3;
        view.setOnTouchListener(new BallTouchListener());
        windowManager.addView(view, ballParams);
        ball = view;
    }

    private void clampBall() {
        if (ball == null) return;
        Point size = ScreenCapture.realSize(windowManager);
        ballParams.x = Math.max(0, Math.min(ballParams.x, size.x - dp(48)));
        ballParams.y = Math.max(0, Math.min(ballParams.y, size.y - dp(48)));
        windowManager.updateViewLayout(ball, ballParams);
    }

    private void setBallVisible(boolean visible) {
        if (ball != null) ball.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    private class BallTouchListener implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        private float downX;
        private float downY;
        private int startX;
        private int startY;
        private boolean dragging;
        private boolean longPressed;
        private final Runnable longPress = () -> {
            longPressed = true;
            showMenu();
        };

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startX = ballParams.x;
                    startY = ballParams.y;
                    dragging = false;
                    longPressed = false;
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downX;
                    float dy = event.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        main.removeCallbacks(longPress);
                        // Moving after a long press turns it into a drag, so the menu is no longer wanted.
                        if (longPressed) removeMenu();
                    }
                    if (dragging) {
                        ballParams.x = startX + Math.round(dx);
                        ballParams.y = startY + Math.round(dy);
                        windowManager.updateViewLayout(view, ballParams);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    main.removeCallbacks(longPress);
                    if (!dragging && !longPressed) onBallClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(longPress);
                    return true;
                default:
                    return false;
            }
        }
    }

    // ---- capture and selection ----

    /** A tap reuses the saved regions; the user only draws regions the first time or after choosing to change them. */
    private void onBallClick() {
        if (busy || destroyed) return;
        removeMenu();
        if (browserMode) {
            // A second tap hides the browser, so it can be dismissed without reaching for its close button.
            if (browserParams != null) removeBrowser();
            else showBrowser();
            return;
        }
        boolean select = !hasSavedRegions();
        if (select && !savedRegions.isEmpty())
            Toast.makeText(context, "屏幕尺寸已变化，请重新圈选区域", Toast.LENGTH_SHORT).show();
        startCapture(select);
    }

    private void startCapture(boolean select) {
        setBrowserMode(false);
        busy = true;
        removeCard();
        // The browser would be captured along with the game and cover the region being recognized.
        removeBrowser();
        setBallVisible(false);
        source.capture(new FrameSource.Callback() {
            @Override public void onFrame(Bitmap frame) {
                if (destroyed) return;
                if (select) showSelection(frame);
                else {
                    setBallVisible(true);
                    recognizeRegions(frame, savedRegions);
                }
            }

            @Override public void onError(String message) {
                if (destroyed) return;
                setBallVisible(true);
                busy = false;
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showSelection(Bitmap frame) {
        FrameLayout root = new FrameLayout(context) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) cancelSelection();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        // Regions saved on another screen size no longer line up, so only reuse them when the size still matches.
        RegionSelectView selector = new RegionSelectView(context, frame,
                hasSavedRegions() ? savedRegions : new ArrayList<>());
        root.addView(selector, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(actionButton("取消", false, this::cancelSelection));
        actions.addView(actionButton("完成", true, () -> finishSelection(frame, selector.getRegions())));
        FrameLayout.LayoutParams actionsParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        actionsParams.setMargins(0, dp(32), dp(16), 0);
        root.addView(actions, actionsParams);

        Point size = ScreenCapture.realSize(windowManager);
        WindowManager.LayoutParams params = overlayParams(size.x, size.y,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        if (Build.VERSION.SDK_INT >= 28)
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try {
            windowManager.addView(root, params);
        } catch (RuntimeException e) {
            setBallVisible(true);
            busy = false;
            Toast.makeText(context, "无法显示选区层：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        selection = root;
        root.setFocusableInTouchMode(true);
        root.requestFocus();
    }

    private TextView actionButton(String text, boolean primary, Runnable action) {
        TextView button = new TextView(context);
        button.setText(text);
        button.setTextColor(primary ? 0xFF202124 : Color.WHITE);
        button.setTextSize(16);
        button.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable background = new GradientDrawable();
        background.setColor(primary ? 0xFFFFD54F : 0xCC202124);
        background.setCornerRadius(dp(20));
        button.setBackground(background);
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.leftMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    private void cancelSelection() {
        removeSelection();
        setBallVisible(true);
        busy = false;
    }

    private void removeSelection() {
        if (selection == null) return;
        try { windowManager.removeView(selection); } catch (RuntimeException ignored) { }
        selection = null;
    }

    private void finishSelection(Bitmap frame, List<RectF> regions) {
        if (regions.isEmpty()) {
            Toast.makeText(context, "请至少圈选一个区域", Toast.LENGTH_SHORT).show();
            return;
        }
        removeSelection();
        setBallVisible(true);
        saveRegions(regions);
        recognizeRegions(frame, regions);
    }

    private void recognizeRegions(Bitmap frame, List<RectF> regions) {
        List<Bitmap> crops = new ArrayList<>();
        for (RectF fractions : regions) crops.add(crop(frame, fractions));
        matcher.setAliases(PokemonAliasStore.load(context, data));
        showCard();
        card.showLoading("识别中……");
        recognizeNext(crops, 0, new ArrayList<>(), 0, null);
    }

    private Bitmap crop(Bitmap frame, RectF fractions) {
        int left = clamp(Math.round(fractions.left * frame.getWidth()), 0, frame.getWidth() - 1);
        int top = clamp(Math.round(fractions.top * frame.getHeight()), 0, frame.getHeight() - 1);
        int right = clamp(Math.round(fractions.right * frame.getWidth()), left + 1, frame.getWidth());
        int bottom = clamp(Math.round(fractions.bottom * frame.getHeight()), top + 1, frame.getHeight());
        return Bitmap.createBitmap(frame, left, top, right - left, bottom - top);
    }

    /**
     * Reads every region on its own, so each region keeps its own result and all of them reach the card.
     * A region that fails to be read does not abort the others.
     */
    private void recognizeNext(List<Bitmap> crops, int index, List<RegionResult> results, int attempts, String failure) {
        if (destroyed) return;
        if (index >= crops.size()) {
            busy = false;
            showRecognized(results, attempts, failure);
            return;
        }
        recognizer.recognize(crops.get(index), PokemonSettings.retries(context), new PokemonRecognizer.Callback() {
            @Override public void onAttempt(int attempt, int total) {
                if (destroyed || card == null) return;
                String where = crops.size() > 1 ? "（区域 " + (index + 1) + "/" + crops.size() + "）" : "";
                String again = attempt == 1 ? "" : "（第 " + attempt + "/" + total + " 次尝试）";
                card.showLoading("识别中……" + where + again);
            }

            @Override public void onResult(List<String> lines, List<MatchCandidate> found, int used) {
                results.add(new RegionResult(lines, found));
                recognizeNext(crops, index + 1, results, attempts + used, failure);
            }

            @Override public void onError(Exception error) {
                String message = error.getMessage() == null ? "文字识别出错" : error.getMessage();
                results.add(new RegionResult(new ArrayList<>(), new ArrayList<>()));
                recognizeNext(crops, index + 1, results, attempts, failure == null ? message : failure);
            }
        });
    }

    /** What one region produced, kept apart so no region's result is lost when the others are read. */
    private static class RegionResult {
        private final List<String> lines;
        private final List<MatchCandidate> candidates;

        RegionResult(List<String> lines, List<MatchCandidate> candidates) {
            this.lines = lines;
            this.candidates = candidates;
        }
    }

    // ---- long-press menu and saved regions ----

    private void showMenu() {
        if (busy || menu != null || ball == null) return;
        Point size = ScreenCapture.realSize(windowManager);
        int width = dp(120);
        int height = dp(192);
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xF2202124);
        background.setCornerRadius(dp(12));
        view.setBackground(background);
        view.addView(menuItem("识别宝可梦", () -> {
            removeMenu();
            setBrowserMode(false);
            onBallClick();
        }));
        view.addView(menuItem("修改区域", () -> {
            removeMenu();
            if (!busy && !destroyed) startCapture(true);
        }));
        view.addView(menuItem("攻略搜索", () -> {
            removeMenu();
            if (!destroyed) showBrowser();
        }));
        view.addView(menuItem("退出", () -> {
            removeMenu();
            onExit.run();
        }));
        view.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) removeMenu();
            return false;
        });
        WindowManager.LayoutParams params = overlayParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        int right = ballParams.x + dp(48) + dp(8);
        params.x = right + width <= size.x ? right : Math.max(0, ballParams.x - dp(8) - width);
        params.y = clamp(ballParams.y, 0, Math.max(0, size.y - height));
        windowManager.addView(view, params);
        menu = view;
    }

    private TextView menuItem(String text, Runnable action) {
        TextView item = new TextView(context);
        item.setText(text);
        item.setTextColor(Color.WHITE);
        item.setTextSize(16);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16), dp(12), dp(16), dp(12));
        item.setOnClickListener(view -> action.run());
        return item;
    }

    private void removeMenu() {
        if (menu == null) return;
        try { windowManager.removeView(menu); } catch (RuntimeException ignored) { }
        menu = null;
    }

    private boolean hasSavedRegions() {
        return !savedRegions.isEmpty() && savedScreen != null
                && savedScreen.equals(ScreenCapture.realSize(windowManager));
    }

    private void saveRegions(List<RectF> regions) {
        savedRegions = new ArrayList<>();
        StringBuilder encoded = new StringBuilder();
        for (RectF region : regions) {
            savedRegions.add(new RectF(region));
            if (encoded.length() > 0) encoded.append(';');
            encoded.append(region.left).append(',').append(region.top).append(',')
                    .append(region.right).append(',').append(region.bottom);
        }
        savedScreen = ScreenCapture.realSize(windowManager);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_REGIONS, encoded.toString())
                .putInt(KEY_SCREEN_W, savedScreen.x).putInt(KEY_SCREEN_H, savedScreen.y)
                .apply();
    }

    private void loadRegions() {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains(KEY_SCREEN_W)) return;
        String encoded = prefs.getString(KEY_REGIONS, null);
        List<RectF> regions = new ArrayList<>();
        if (encoded == null) {
            // Upgrade from the single region saved by earlier versions.
            RectF legacy = new RectF(prefs.getFloat(KEY_LEFT, 0), prefs.getFloat(KEY_TOP, 0),
                    prefs.getFloat(KEY_RIGHT, 0), prefs.getFloat(KEY_BOTTOM, 0));
            if (isValidRegion(legacy)) regions.add(legacy);
        } else {
            for (String part : encoded.split(";")) {
                String[] values = part.split(",");
                if (values.length != 4) continue;
                try {
                    RectF region = new RectF(Float.parseFloat(values[0]), Float.parseFloat(values[1]),
                            Float.parseFloat(values[2]), Float.parseFloat(values[3]));
                    if (isValidRegion(region)) regions.add(region);
                } catch (NumberFormatException ignored) { }
            }
        }
        savedRegions = regions;
        savedScreen = new Point(prefs.getInt(KEY_SCREEN_W, 0), prefs.getInt(KEY_SCREEN_H, 0));
    }

    private static boolean isValidRegion(RectF region) {
        return region.left >= 0 && region.top >= 0 && region.right <= 1 && region.bottom <= 1
                && region.left < region.right && region.top < region.bottom;
    }

    // ---- result card ----

    /** Shows the result of every region: all candidates end up on the card, each labelled with its region. */
    private void showRecognized(List<RegionResult> results, int attempts, String failure) {
        showCard();
        candidates = new ArrayList<>();
        candidateOrigins = new ArrayList<>();
        boolean anyText = false;
        StringBuilder texts = new StringBuilder();
        for (int i = 0; i < results.size(); i++) {
            RegionResult result = results.get(i);
            String origin = results.size() > 1 ? "区域" + (i + 1) : null;
            for (MatchCandidate candidate : result.candidates) {
                int at = indexOfCandidate(candidate.getPokemon().getId());
                if (at < 0) {
                    candidates.add(candidate);
                    candidateOrigins.add(origin);
                } else if (isBetter(candidate, candidates.get(at))) {
                    // The same Pokemon read in several regions is shown once, under the region that matched best.
                    candidates.set(at, candidate);
                    candidateOrigins.set(at, origin);
                }
            }
            // Show only Chinese text, the same way names are matched, so symbols and HP do not clutter the message.
            List<String> seen = new ArrayList<>();
            for (String line : result.lines) {
                String cleaned = PokemonMatcher.normalize(line);
                if (!cleaned.isEmpty()) seen.add(cleaned);
            }
            if (seen.isEmpty()) continue;
            anyText = true;
            if (texts.length() > 0) texts.append('\n');
            texts.append(origin == null ? "识别到的文字：" : origin + "：").append(String.join(" / ", seen));
        }
        if (!candidates.isEmpty()) {
            showCandidate(0);
            return;
        }
        if (!anyText && failure != null) {
            card.showManualSearch("识别失败", failure + "\n可以直接输入名字搜索。", "");
            return;
        }
        String tried = attempts > 1 ? "（已尝试 " + attempts + " 次）" : "";
        String message = anyText
                ? texts + "\n名字库中没有匹配项。可以直接输入名字搜索，或重新圈选。" + tried
                : "区域内没有识别到汉字。可以直接输入名字搜索，或重新圈选。" + tried;
        card.showManualSearch("未识别到宝可梦", message, "");
    }

    private int indexOfCandidate(int pokemonId) {
        for (int i = 0; i < candidates.size(); i++)
            if (candidates.get(i).getPokemon().getId() == pokemonId) return i;
        return -1;
    }

    private static boolean isBetter(MatchCandidate candidate, MatchCandidate current) {
        return candidate.getScore() > current.getScore() || (candidate.isExact() && !current.isExact());
    }

    private void showCandidate(int index) {
        if (card == null || index < 0 || index >= candidates.size()) return;
        shownName = candidates.get(index).getPokemon().getName();
        MatchupReport report = TypeMatchups.analyze(data, candidates.get(index).getPokemon());
        card.showReport(candidates, index, report, candidateOrigins);
    }

    private void showCard() {
        if (card != null) return;
        Point size = ScreenCapture.realSize(windowManager);
        card = new ResultCardView(context, Math.round(size.y * 0.55f), new ResultCardView.Listener() {
            @Override public void onClose() { removeCard(); }
            @Override public void onSelect(int candidateIndex) { showCandidate(candidateIndex); }
            @Override public void onSearch(String query) { searchManually(query); }
            @Override public void onSearchModeChanged(boolean enabled) { setCardSearchMode(enabled); }
        });
        cardParams = overlayParams(Math.min(size.x - 2 * dp(12), dp(380)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        cardParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        cardParams.y = dp(24);
        windowManager.addView(card, cardParams);
        // Windows added later sit on top, so re-add the ball to keep it reachable above the card.
        if (ball != null) {
            windowManager.removeView(ball);
            windowManager.addView(ball, ballParams);
        }
    }

    private void removeCard() {
        if (card == null) return;
        try { windowManager.removeView(card); } catch (RuntimeException ignored) { }
        card = null;
        cardParams = null;
    }

    private void searchManually(String query) {
        if (card == null) return;
        if (query == null || query.trim().isEmpty()) {
            card.showManualSearch("未找到宝可梦", "请输入宝可梦名称后搜索。", "");
            return;
        }
        matcher.setAliases(PokemonAliasStore.load(context, data));
        candidates = matcher.search(query.trim());
        // Typed results do not come from a region, so they are shown without a region label.
        candidateOrigins = new ArrayList<>();
        if (candidates.isEmpty()) {
            card.showManualSearch("未找到宝可梦", "没有找到匹配项，请检查名称后重试。", query.trim());
        } else showCandidate(0);
    }

    private void setCardSearchMode(boolean enabled) {
        if (card == null || cardParams == null) return;
        if (enabled) cardParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        else cardParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        try { windowManager.updateViewLayout(card, cardParams); } catch (RuntimeException ignored) { }
        if (!enabled) {
            android.view.inputmethod.InputMethodManager inputMethod =
                    (android.view.inputmethod.InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethod != null) inputMethod.hideSoftInputFromWindow(card.getWindowToken(), 0);
        }
    }

    // ---- guide browser ----

    private void showBrowser() {
        if (browserParams != null) return;
        if (browser == null) {
            try {
                browser = new GuideBrowserView(context, new GuideBrowserView.Listener() {
                    @Override public void onClose() { removeBrowser(); }
                    @Override public void onInputModeChanged(boolean enabled) { setBrowserInputMode(enabled); }
                });
            } catch (RuntimeException e) {
                Toast.makeText(context, "无法创建浏览器：" + e.getMessage(), Toast.LENGTH_LONG).show();
                return;
            }
        }
        Point size = ScreenCapture.realSize(windowManager);
        boolean landscape = size.x > size.y;
        int margin = dp(12);
        WindowManager.LayoutParams params;
        if (landscape) {
            // Leave the left half free so the game stays visible while reading.
            params = overlayParams(Math.round(size.x * 0.5f), size.y - 2 * margin,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            params.gravity = Gravity.TOP | Gravity.END;
            params.x = margin;
            params.y = margin;
        } else {
            params = overlayParams(size.x - 2 * margin, Math.round(size.y * 0.6f),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.y = dp(24);
        }
        // Windows added through WindowManager are not hardware accelerated by default, which WebView needs.
        params.flags |= WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        try {
            windowManager.addView(browser, params);
        } catch (RuntimeException e) {
            Toast.makeText(context, "无法显示浏览器：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        browserParams = params;
        setBrowserMode(true);
        browser.onShow();
        // Windows added later sit on top, so re-add the ball to keep it reachable above the browser.
        if (ball != null) {
            windowManager.removeView(ball);
            windowManager.addView(ball, ballParams);
        }
        if (shownName != null && !shownName.equals(guideName)) {
            guideName = shownName;
            browser.prefill(shownName + " 宝可梦 攻略");
            browser.search(shownName + " 宝可梦 攻略");
        } else if (!browser.hasPage()) {
            browser.focusInput();
        }
    }

    /** Hides the browser window. The page is kept and shown again by the next showBrowser(). */
    private void removeBrowser() {
        if (browserParams == null || browser == null) return;
        browser.onHide();
        try { windowManager.removeView(browser); } catch (RuntimeException ignored) { }
        browserParams = null;
    }

    private void setBrowserMode(boolean enabled) {
        if (browserMode == enabled) return;
        browserMode = enabled;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BROWSER_MODE, enabled).apply();
    }

    private void setBrowserInputMode(boolean enabled) {
        if (browser == null || browserParams == null) return;
        if (enabled) browserParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        else browserParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        try { windowManager.updateViewLayout(browser, browserParams); } catch (RuntimeException ignored) { }
    }

    // ---- helpers ----

    private WindowManager.LayoutParams overlayParams(int width, int height, int flags) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height, windowType, flags,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        return params;
    }

    private int dp(int value) { return Ui.dp(context, value); }

    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
