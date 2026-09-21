package com.example.offlineocr;

import android.animation.ValueAnimator;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 融合版本：AssistiveTouch 风格悬浮球 + 状态机 + 隐蔽型 HUD + 原有知识库加载逻辑。
 */
public class FloatingService extends Service {

    private static final String TAG = "FloatingService";

    // =========================
    // 状态机
    // =========================
    public static final int STATE_IDLE = 0;
    public static final int STATE_WORKING = 1;
    public static final int STATE_SUCCESS = 2;
    public static final int STATE_FAILURE = 3;

    private static final long SUCCESS_DURATION_MS = 3000L;
    private static final long FAILURE_DURATION_MS = 3000L;

    // =========================
    // UI 尺寸 / 颜色
    // =========================
    private static final int BALL_SIZE_DP = 62;
    private static final int EDGE_MARGIN_DP = 12;
    private static final int HUD_WIDTH_DP = 238; // 宽度变窄，更隐蔽
    private static final int HUD_MARGIN_DP = 16;

    private static final int COLOR_IDLE = Color.rgb(110, 110, 115);
    private static final int COLOR_WORKING = Color.rgb(52, 120, 246);
    private static final int COLOR_SUCCESS = Color.rgb(52, 199, 89);
    private static final int COLOR_FAILURE = Color.rgb(255, 59, 48);

    private static final String PREF_NAME = "floating_ball_prefs";
    private static final String PREF_SIDE_LEFT = "side_left";
    private static final String PREF_Y = "y";

    // =========================
    // 原有核心业务对象
    // =========================
    private KnowledgeBase knowledgeBase;
    private AnswerResolver answerResolver;

    // =========================
    // 回答引擎桥接
    // =========================
    public interface AnswerEngine {
        AnswerResult resolve(QuestionData question);
    }

    public static final class AnswerResult {
        public final boolean success;
        public final String answer;
        public final String evidence;

        private AnswerResult(boolean success, String answer, String evidence) {
            this.success = success;
            this.answer = answer;
            this.evidence = evidence;
        }

        public static AnswerResult success(String answer, String evidence) {
            return new AnswerResult(true, safe(answer), safe(evidence));
        }

        public static AnswerResult failure(String evidence) {
            return new AnswerResult(false, "", safe(evidence));
        }

        private static String safe(String text) {
            return text == null ? "" : text.trim();
        }
    }

    private static volatile AnswerEngine answerEngine;
    private static volatile FloatingService instance;

    public static void setAnswerEngine(AnswerEngine engine) {
        answerEngine = engine;
    }

    public static void setAnswerResolver(
            AnswerResolver resolver,
            KnowledgeBase knowledgeBase) {

        if (resolver == null) {
            throw new IllegalArgumentException("resolver == null");
        }

        setAnswerEngine(question -> {
            String answer = null;
            try {
                answer = resolver.resolve(question);
            } catch (Throwable t) {
                Log.e(TAG, "AnswerResolver.resolve failed", t);
            }

            String evidence = findTopEvidence(knowledgeBase, question);

            if (TextUtils.isEmpty(answer)) {
                return AnswerResult.failure(evidence);
            }

            return AnswerResult.success(answer, evidence);
        });
    }

    private static String findTopEvidence(KnowledgeBase knowledgeBase, QuestionData question) {
        if (knowledgeBase == null || question == null) {
            return "";
        }

        String query = buildEvidenceQuery(question);
        if (TextUtils.isEmpty(query)) {
            return "";
        }

        try {
            List<KnowledgeSearchHit> hits = knowledgeBase.search(query, 1);
            if (hits == null || hits.isEmpty()) {
                return "";
            }

            KnowledgeSearchHit hit = hits.get(0);
            if (hit == null || hit.entry == null) {
                return "";
            }

            String text = hit.entry.text;
            if (TextUtils.isEmpty(text)) {
                text = hit.entry.markdownContent;
            }

            return trimEvidence(text);

        } catch (Throwable t) {
            Log.e(TAG, "KnowledgeBase evidence search failed", t);
            return "";
        }
    }

    private static String buildEvidenceQuery(QuestionData question) {
        StringBuilder sb = new StringBuilder();
        if (!TextUtils.isEmpty(question.stem)) {
            sb.append(question.stem);
        } else if (!TextUtils.isEmpty(question.rawStem)) {
            sb.append(question.rawStem);
        }

        if (question.options != null) {
            for (String optionText : question.options.values()) {
                if (TextUtils.isEmpty(optionText)) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(optionText);
            }
        }
        return sb.toString().trim();
    }

    private static String trimEvidence(String text) {
        if (TextUtils.isEmpty(text)) return "";
        String value = text.replace('\n', ' ').replace('\r', ' ').trim();
        value = value.replaceAll("\\s+", " ");
        final int maxLength = 260;
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "…";
    }

    public static FloatingService getInstance() {
        return instance;
    }

    // =========================
    // Android / UI 变量
    // =========================
    private WindowManager windowManager;
    private WindowManager.LayoutParams bubbleParams;
    private AssistiveBallView bubbleView;

    private WindowManager.LayoutParams hudParams;
    private View hudView;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService answerExecutor = Executors.newSingleThreadExecutor();
    private volatile boolean answering = false;
    private final DecelerateInterpolator snapInterpolator = new DecelerateInterpolator();

    private Runnable stateResetRunnable;
    private ValueAnimator snapAnimator;
    private SharedPreferences preferences;

    private int ballSizePx;
    private int edgeMarginPx;
    private int hudMarginPx;

    @Override
    public void onCreate() {
        super.onCreate();
        answerEngine = null;
        instance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        preferences = getSharedPreferences(PREF_NAME, MODE_PRIVATE);

        ballSizePx = dp(BALL_SIZE_DP);
        edgeMarginPx = dp(EDGE_MARGIN_DP);
        hudMarginPx = dp(HUD_MARGIN_DP);

        // ==========================================
        // 原有逻辑：在 Service 创建时加载知识库与处理器
        // ==========================================
        knowledgeBase = new KnowledgeBase();
        try {
            knowledgeBase.load(this);
            answerResolver = new AnswerResolver(knowledgeBase);
            // 接入到当前文件的悬浮球状态机引擎中
            setAnswerResolver(answerResolver, knowledgeBase);
            Log.d(TAG, "知识库加载成功，entries=" + knowledgeBase.size());
        } catch (Exception e) {
            Log.e(TAG, "知识库加载失败", e);
            Toast.makeText(this, "知识库加载失败", Toast.LENGTH_SHORT).show();
        }

        createBubble();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    // ============================================================
    // 悬浮球交互
    // ============================================================

    private void createBubble() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && !Settings.canDrawOverlays(this)) {
            Log.e(TAG, "悬浮窗权限未开启，无法创建悬浮球");
            return;
        }

        bubbleView = new AssistiveBallView(this);
        bubbleView.setState(STATE_IDLE);
        bubbleView.setContentDescription("AI 答题悬浮球");

        bubbleParams = new WindowManager.LayoutParams(
                ballSizePx,
                ballSizePx,
                getOverlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );

        bubbleParams.gravity = Gravity.TOP | Gravity.LEFT;
        bubbleParams.x = getDefaultBubbleX();
        bubbleParams.y = getDefaultBubbleY();

        loadBubblePosition();

        try {
            windowManager.addView(bubbleView, bubbleParams);
        } catch (Exception e) {
            Log.e(TAG, "添加悬浮球失败", e);
            bubbleView = null;
            return;
        }

        bubbleView.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int originalX;
            private int originalY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        originalX = bubbleParams.x;
                        originalY = bubbleParams.y;
                        moved = false;
                        return true;

                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;

                        if (!moved && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6))) {
                            moved = true;
                        }

                        if (moved) {
                            cancelSnapAnimation();
                            bubbleParams.x = clampX(originalX + Math.round(dx));
                            bubbleParams.y = clampY(originalY + Math.round(dy));
                            try {
                                windowManager.updateViewLayout(bubbleView, bubbleParams);
                            } catch (Exception ignored) {}
                        }
                        return true;

                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (moved) {
                            snapBubbleToNearestEdge();
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            onBubbleClicked();
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });

        bubbleView.post(() -> {
            bubbleParams.x = clampX(bubbleParams.x);
            bubbleParams.y = clampY(bubbleParams.y);
            try {
                windowManager.updateViewLayout(bubbleView, bubbleParams);
            } catch (Exception ignored) {}
        });
    }

    private void onBubbleClicked() {
        removeHud();
        if (bubbleView == null) return;

        if (answering) {
            return;
        }

        answering = true;
        setBallState(STATE_WORKING, 0);

        QuestionAccessibilityService service = QuestionAccessibilityService.getInstance();
        if (service == null) {
            showFailure("", "无障碍服务还没有连接");
            return;
        }

        QuestionData question = service.getCurrentQuestion();
        if (question == null) {
            showFailure("", "没有识别到当前题");
            return;
        }

        Log.d("QUESTION_TEST", "==============================");
        Log.d("QUESTION_TEST", "number = " + question.number);
        Log.d("QUESTION_TEST", "type = " + question.typeText);
        Log.d("QUESTION_TEST", "stem = " + question.stem);
        Log.d("QUESTION_TEST", "rawStem = " + question.rawStem);
        Log.d("QUESTION_TEST", "blankCount = " + question.blankCount);

        if (question.fillInputs != null) {
            for (QuestionData.FillInput input : question.fillInputs) {
                Log.d("QUESTION_TEST", "INPUT[" + input.index + "]"
                        + " text=" + input.text
                        + " hint=" + input.hint
                        + " desc=" + input.contentDescription
                        + " bounds=" + input.bounds
                        + " editable=" + input.editable
                        + " visible=" + input.visible
                        + " class=" + input.className);
            }
        }
        Log.d("QUESTION_TEST", "==============================");
        Log.d(TAG, "QUESTION = " + question);

        AnswerEngine engine = answerEngine;
        if (engine == null) {
            showFailure("", "知识库还没有加载");
            return;
        }

        answerExecutor.execute(() -> {
            AnswerResult result;
            try {
                result = engine.resolve(question);
            } catch (Throwable t) {
                Log.e(TAG, "回答引擎异常", t);
                result = AnswerResult.failure("");
            }

            AnswerResult finalResult = result == null ? AnswerResult.failure("") : result;

            mainHandler.post(() -> {
                answering = false;
                if (finalResult.success) {
                    showSuccess(finalResult.answer, finalResult.evidence);
                } else {
                    showFailure(finalResult.evidence, "知识库暂无足够依据");
                }
            });
        });
    }

    // ============================================================
    // 状态机与 HUD 显示
    // ============================================================

    public void setBallState(int state, long resetDelayMs) {
        if (bubbleView == null) return;
        if (stateResetRunnable != null) {
            mainHandler.removeCallbacks(stateResetRunnable);
            stateResetRunnable = null;
        }
        bubbleView.setState(state);
        if (resetDelayMs > 0L) {
            stateResetRunnable = () -> {
                if (bubbleView != null) bubbleView.setState(STATE_IDLE);
                stateResetRunnable = null;
            };
            mainHandler.postDelayed(stateResetRunnable, resetDelayMs);
        }
    }

    public void showSuccess(String answer, String evidence) {
        setBallState(STATE_SUCCESS, SUCCESS_DURATION_MS);
        // 去除“答案”标题，直接传 null
        showHud(
                null,
                TextUtils.isEmpty(answer) ? "已命中" : answer,
                evidence,
                true,
                SUCCESS_DURATION_MS
        );
    }

    public void showFailure(String evidence, String fallbackMessage) {
        setBallState(STATE_FAILURE, FAILURE_DURATION_MS);

        boolean hasEvidence = !TextUtils.isEmpty(evidence);
        String body;

        if (hasEvidence) {
            body = evidence;
        } else if (!TextUtils.isEmpty(fallbackMessage)) {
            body = fallbackMessage;
        } else {
            body = "超纲";
        }

        // 失败也统一去掉标题，只展示核心文案以保持隐蔽
        showHud(
                null,
                body,
                "",
                false,
                FAILURE_DURATION_MS
        );
    }

    private void showHud(String title, String body, String evidence, boolean showEvidence, long durationMs) {
        removeHud();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // 上下内边距略微压缩，使其显得更细致
        root.setPadding(dp(14), dp(10), dp(14), dp(10));
        root.setBackground(createHudBackground());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            root.setElevation(dp(4)); // 降低阴影高度
        }

        // 只有显式传入标题时才添加 titleView (现已隐藏)
        if (!TextUtils.isEmpty(title)) {
            TextView titleView = new TextView(this);
            titleView.setText(title);
            titleView.setTextColor(Color.WHITE);
            titleView.setTextSize(12);
            titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            titleView.setMaxLines(1);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(titleView, new LinearLayout.LayoutParams(-1, -2));
        }

        if (!TextUtils.isEmpty(body)) {
            TextView bodyView = new TextView(this);
            bodyView.setText(body);
            bodyView.setTextColor(Color.WHITE);
            bodyView.setTextSize(15); // 缩小到约 15sp
            bodyView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            bodyView.setPadding(0, TextUtils.isEmpty(title) ? 0 : dp(3), 0, 0);
            bodyView.setMaxLines(4);
            bodyView.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(bodyView, new LinearLayout.LayoutParams(-1, -2));
        }

        if (showEvidence && !TextUtils.isEmpty(evidence)) {
            TextView evidenceLabel = new TextView(this);
            evidenceLabel.setText("依据");
            evidenceLabel.setTextColor(0x99FFFFFF); // 更弱的文本颜色
            evidenceLabel.setTextSize(9);
            evidenceLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            evidenceLabel.setPadding(0, dp(4), 0, 0);
            root.addView(evidenceLabel, new LinearLayout.LayoutParams(-1, -2));

            TextView evidenceView = new TextView(this);
            evidenceView.setText(evidence);
            evidenceView.setTextColor(0xCCFFFFFF);
            evidenceView.setTextSize(10.5f); // 知识片段缩小到约 10.5sp
            evidenceView.setPadding(0, dp(2), 0, 0);
            evidenceView.setMaxLines(2); // 最多显示两行
            evidenceView.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(evidenceView, new LinearLayout.LayoutParams(-1, -2));
        }

        hudView = root;

        // 提前测量 View 的高度，以实现垂直居中计算
        int widthSpec = View.MeasureSpec.makeMeasureSpec(dp(HUD_WIDTH_DP), View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        hudView.measure(widthSpec, heightSpec);
        int measuredHeight = hudView.getMeasuredHeight();

        hudParams = createHudParams(measuredHeight);

        try {
            windowManager.addView(hudView, hudParams);
        } catch (Exception e) {
            Log.e(TAG, "显示 HUD 失败", e);
            hudView = null;
            hudParams = null;
            return;
        }

        mainHandler.postDelayed(this::removeHud, durationMs);
    }

    private WindowManager.LayoutParams createHudParams(int hudHeight) {
        int[] ballLocation = new int[2];
        if (bubbleView != null) {
            bubbleView.getLocationOnScreen(ballLocation);
        } else {
            ballLocation[0] = getDefaultBubbleX();
            ballLocation[1] = getDefaultBubbleY();
        }

        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        int screenWidth = dm.widthPixels;
        int screenHeight = dm.heightPixels;
        int hudWidth = dp(HUD_WIDTH_DP);

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                hudWidth, -2, getOverlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );

        params.gravity = Gravity.TOP | Gravity.LEFT;
        boolean ballOnLeft = ballLocation[0] < screenWidth / 2;

        if (ballOnLeft) {
            params.x = Math.min(screenWidth - hudWidth - hudMarginPx, ballLocation[0] + ballSizePx + hudMarginPx);
        } else {
            params.x = Math.max(hudMarginPx, ballLocation[0] - hudWidth - hudMarginPx);
        }

        // 核心对齐逻辑：使 HUD 与悬浮球垂直居中
        int ballCenterY = ballLocation[1] + (ballSizePx / 2);
        int targetY = ballCenterY - (hudHeight / 2);

        // 限制在屏幕内不越界
        params.y = Math.max(hudMarginPx, Math.min(targetY, screenHeight - hudHeight - hudMarginPx));

        return params;
    }

    private android.graphics.drawable.GradientDrawable createHudBackground() {
        android.graphics.drawable.GradientDrawable drawable = new android.graphics.drawable.GradientDrawable();
        // 约 90% 透明度的深黑色背景，代替原本的灰块（E6 约等于 90% alpha）
        drawable.setColor(0xE6111111);
        drawable.setCornerRadius(dp(8)); // 更小的圆角
        drawable.setStroke(dp(1), 0x1AFFFFFF); // 极淡的边框描边，削弱边界感
        return drawable;
    }

    public void removeHud() {
        if (hudView == null) return;
        try {
            windowManager.removeView(hudView);
        } catch (Exception ignored) {}
        hudView = null;
        hudParams = null;
    }

    // ============================================================
    // 自动吸边
    // ============================================================
    private void snapBubbleToNearestEdge() {
        if (bubbleView == null || bubbleParams == null) return;
        cancelSnapAnimation();

        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        int screenWidth = dm.widthPixels;

        int leftX = edgeMarginPx;
        int rightX = screenWidth - ballSizePx - edgeMarginPx;
        int targetX = (bubbleParams.x + ballSizePx / 2 < screenWidth / 2) ? leftX : rightX;
        int startX = bubbleParams.x;
        int targetY = clampY(bubbleParams.y);

        snapAnimator = ValueAnimator.ofInt(startX, targetX);
        snapAnimator.setDuration(220L);
        snapAnimator.setInterpolator(snapInterpolator);
        snapAnimator.addUpdateListener(animation -> {
            bubbleParams.x = (Integer) animation.getAnimatedValue();
            bubbleParams.y = targetY;
            try { windowManager.updateViewLayout(bubbleView, bubbleParams); } catch (Exception ignored) {}
        });
        snapAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                saveBubblePosition();
                snapAnimator = null;
            }
        });
        snapAnimator.start();
    }

    private void cancelSnapAnimation() {
        if (snapAnimator != null) {
            snapAnimator.cancel();
            snapAnimator = null;
        }
    }

    // ============================================================
    // 位置持久化
    // ============================================================
    private void saveBubblePosition() {
        if (bubbleParams == null) return;
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        boolean sideLeft = bubbleParams.x + ballSizePx / 2 < dm.widthPixels / 2;
        preferences.edit()
                .putBoolean(PREF_SIDE_LEFT, sideLeft)
                .putInt(PREF_Y, clampY(bubbleParams.y))
                .apply();
    }

    private void loadBubblePosition() {
        if (preferences == null || bubbleParams == null || !preferences.contains(PREF_SIDE_LEFT)) return;
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        boolean sideLeft = preferences.getBoolean(PREF_SIDE_LEFT, false);
        int y = preferences.getInt(PREF_Y, getDefaultBubbleY());
        bubbleParams.x = sideLeft ? edgeMarginPx : dm.widthPixels - ballSizePx - edgeMarginPx;
        bubbleParams.y = clampY(y);
    }

    // ============================================================
    // 坐标与工具
    // ============================================================
    private int getDefaultBubbleX() {
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        return dm.widthPixels - ballSizePx - edgeMarginPx;
    }

    private int getDefaultBubbleY() {
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        return Math.max(edgeMarginPx, dm.heightPixels / 2 - ballSizePx / 2);
    }

    private int clampX(int x) {
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        return Math.max(edgeMarginPx, Math.min(x, Math.max(edgeMarginPx, dm.widthPixels - ballSizePx - edgeMarginPx)));
    }

    private int clampY(int y) {
        DisplayMetrics dm = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(dm);
        return Math.max(edgeMarginPx, Math.min(y, Math.max(edgeMarginPx, dm.heightPixels - ballSizePx - edgeMarginPx)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int getOverlayWindowType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
    }

    @Override
    public void onDestroy() {
        if (stateResetRunnable != null) {
            mainHandler.removeCallbacks(stateResetRunnable);
            stateResetRunnable = null;
        }

        cancelSnapAnimation();
        removeHud();
        answerExecutor.shutdownNow();

        if (bubbleView != null && windowManager != null) {
            try {
                windowManager.removeView(bubbleView);
            } catch (Exception ignored) {
            }
            bubbleView = null;
        }

        if (instance == this) {
            instance = null;
        }

        answerEngine = null;

        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    // ============================================================
    // 自绘 AssistiveTouch 球
    // ============================================================
    private static final class AssistiveBallView extends View {
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int state = STATE_IDLE;

        AssistiveBallView(Context context) {
            super(context);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            setWillNotDraw(false);
            circlePaint.setStyle(Paint.Style.FILL);
            circlePaint.setShadowLayer(12f, 0f, 4f, 0x66000000);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(1.8f);
            ringPaint.setColor(0x55FFFFFF);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.DEFAULT);
        }

        void setState(int state) {
            this.state = state;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = Math.min(getWidth(), getHeight()) * 0.42f;

            circlePaint.setColor(getStateColor(state));
            canvas.drawCircle(cx, cy, radius, circlePaint);
            canvas.drawCircle(cx, cy, radius, ringPaint);

            Paint inner = new Paint(Paint.ANTI_ALIAS_FLAG);
            inner.setColor(0x22FFFFFF);
            canvas.drawCircle(cx, cy, radius * 0.70f, inner);

            textPaint.setTextSize(radius * 0.48f);
            String label;
            switch (state) {
                case STATE_WORKING: label = "…"; break;
                case STATE_SUCCESS: label = "✓"; break;
                case STATE_FAILURE: label = "!"; break;
                default: label = "〇"; break;
            }
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(label, cx, baseline, textPaint);
        }

        private int getStateColor(int currentState) {
            switch (currentState) {
                case STATE_WORKING: return COLOR_WORKING;
                case STATE_SUCCESS: return COLOR_SUCCESS;
                case STATE_FAILURE: return COLOR_FAILURE;
                default: return COLOR_IDLE;
            }
        }
    }
}