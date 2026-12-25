package com.lab.hv;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RecordingCanvas;
import android.graphics.Shader.TileMode;
import android.graphics.Typeface;
import android.os.Process;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.os.Build.VERSION;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.view.View.MeasureSpec;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.OverScroller;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.lab.hv.util.AppStrings;
import com.lab.hv.util.HdrColor;
import com.lab.hv.util.LyricsStyleStore;
import top.izuna.yuling.R.string;
import com.lab.xui.Interpolator.BezierControl;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NowPlayingLyricsTickerView extends FrameLayout {

   public static final class CompactLyricSnapshot {
      @NonNull public final String text;
      public final float revealedCodePoints;
      public final boolean karaoke;

      CompactLyricSnapshot(@NonNull String text, float revealedCodePoints, boolean karaoke) {
         this.text = text;
         this.revealedCodePoints = Math.max(0.0F, revealedCodePoints);
         this.karaoke = karaoke;
      }
   }
   /** A mixed-format translation may start at most this long before its word-by-word line. */
   private static final long MIXED_TRANSLATION_LEAD_MS = 1000L;
   private static final Pattern LRC_TIME_PATTERN = Pattern.compile("[\\[<](?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})(?:[\\.:,](\\d{1,3}))?[\\]>]");
   private static final long LINE_SCROLL_DURATION_MS = 600L;
   /** After a manual scroll ends (finger up, fling settled) the lyrics follow the song again. */
   private static final long MANUAL_SCROLL_RESUME_DELAY_MS = 600L;
   private static final int ROW_CHAR_COUNT = 8;
   private static final float ACTIVE_ROW_CONTROL_MAGNIFY_RATIO = 0.04F;
   private static final float ACTIVE_ANCHOR_ROW_INDEX = 1.35F;
   private static final float WIDE_ACTIVE_ANCHOR_ROW_INDEX = 4.0F;
   private static final float CLICK_MOVE_CANCEL_DP = 6.0F;
   private static final float LAG_VISUAL_STRENGTH = 1.8F;
   private static final float LAG_PULL_FACTOR = 0.24F;
   private static final float LAG_MAX_OFFSET_ROW_RATIO = 0.72F;
   private static final float LAG_MAX_OFFSET_VIEWPORT_RATIO = 0.16F;
   private static final float LAG_ROW_DISTANCE_DECAY = 0.82F;
   private static final float LAG_MIN_ROW_STRENGTH = 0.2F;
   private static final float LAG_RELEASE_TRIGGER_PROGRESS = 0.36F;
   private static final long LAG_RELEASE_STAGGER_MS = 38L;
   private static final long LAG_RETURN_DURATION_MS = 1400L;
   /** A line change's scroll (920 ms: 800 felt a little quick for line-by-line following). */
   private static final long TRACK_SCROLL_ANIM_MS = 920L;
   private static final float TRACK_EDGE_SPACER_DP = 300.0F;
   private static final float NON_TARGET_ALPHA = 0.3F;
   /** Each line beyond the next one is this much fainter, down to this share of the standby alpha. */
   private static final float DISTANCE_ALPHA_STEP = 0.86F;
   private static final float DISTANCE_ALPHA_FLOOR = 0.35F;
   private static final float TRANSLATION_ALPHA = 0.7F;
   // Shared by karaoke rows waiting off-anchor and unrevealed glyphs in the target row.
   private static final float KARAOKE_STANDBY_ALPHA_DARK = 0.3F;
   private static final float KARAOKE_STANDBY_ALPHA_LIGHT = 0.62F;
   // 浅色纸底上 0.3 的未唱色基本等于消失，浅色单独抬到 0.62。
   private float karaokeStandbyAlpha = KARAOKE_STANDBY_ALPHA_DARK;
   /** Monet rainbow: waiting rows stay white on the dark stage; light mode uses a light grey. */
   private static final int MONET_RAINBOW_WAITING_COLOR = 0xFF95CEFF;
   /** Light-mode waiting-row ink; with the standby alpha this renders as a light grey on paper. */
   private static final int MONET_RAINBOW_LIGHT_WAITING_COLOR = 0xFF7A7A7A;
   private static final int MONET_RAINBOW_FINISHED_COLOR = 0xFFFFFFFF;
   /** Waiting rows use a gentle alpha so light grey stays readable without turning heavy. */
   private static final float MONET_RAINBOW_STANDBY_ALPHA = 0.55F;

   // Semantic focus-character accent and its burst of particles around the active lyric.
   private static final int FOCUS_EFFECT_HEART = 0;
   private static final int FOCUS_EFFECT_SPARKLE = 1;
   private static final int FOCUS_EFFECT_NOTE = 2;
   private static final int FOCUS_EFFECT_DROP = 3;
   private static final int FOCUS_EFFECT_FIRE = 4;
   private static final long FOCUS_EFFECT_LEAD_MS = 180L;
   /** One keyword owns two seconds; several keywords in one line stack that duration. */
   private static final long FOCUS_EFFECT_UNIT_MS = 2000L;
   private static final long FOCUS_EFFECT_FADE_OUT_MS = 650L;
   private static final long FOCUS_EFFECT_EMIT_TAIL_MS = 1050L;
   private static final int FOCUS_HEART_BASE_PARTICLES = 28;
   private static final int FOCUS_HEART_BASE_BIG = 8;
   private static final int FOCUS_BASE_PARTICLES = 20;
   private static final int FOCUS_BASE_BIG = 5;
   private static final int FOCUS_MAX_PARTICLES = 96;
   private static final String[] FOCUS_KEYWORDS = {
         // English love / affection / romance words and phrases.
         "i love you", "love you", "falling in love", "fall in love", "in love", "my love", "be mine",
         "sweetheart", "sweet heart", "sweetie", "beloved", "darling", "lover", "lovers", "loving", "loved",
         "loves", "love", "adore", "adored", "adoring", "lovely", "cherish", "romance", "romantic",
         "passion", "passionate", "affection", "affectionate",
         "devotion", "devoted", "tender", "tenderness", "kisses", "kissing", "kissed", "kiss",
         "hearts", "heartbeat", "heartache", "heart", "soulmate", "valentine", "forever", "eternal",
         "embrace", "cuddles", "cuddle", "hugging", "hugged", "hugs", "hug", "honey", "crush",
         "flirt", "flirting", "intimacy", "intimate", "marry me",
         // Japanese love words.
         "愛してます", "愛してる", "愛している", "愛する", "愛しい", "愛おしい", "恋してる", "恋している",
         "恋しい", "恋する", "恋愛", "恋人たち", "恋人", "恋", "大好き", "好き", "接吻", "キス", "ラブレター",
         "ラブ", "ロマンチック", "ロマンス", "ハート", "抱きしめて", "抱きしめたい", "ハグ", "ぎゅっと",
         "片思い", "両想い", "告白", "ときめき", "ときめく", "キュン", "永遠",
         // Chinese love words.
         "爱心", "愛心", "爱", "愛"
   };
   /** Effect kind per keyword; HEART is 0, so every entry defaults to the heart effect until
    *  more keyword-specific effects are wired in later. */
   private static final int[] FOCUS_KEYWORD_KINDS = new int[FOCUS_KEYWORDS.length];

   private static final String[] FOCUS_ROMANCE_EN = {
         "I love you", "You are my everything", "Forever and always", "My heart belongs to you",
         "You are my sunshine", "Love you to the moon and back", "You complete me", "Always in my heart",
         "I adore you", "You light up my world", "My one and only", "You are my destiny",
         "Every heartbeat is yours", "I fell for you", "Lost in your eyes", "You make my heart smile",
         "With you, I am home", "You are my dream come true", "My love never fades",
         "Together is my favorite place", "Holding you feels like home", "You are the poetry in my heart",
         "You own my heart", "I cherish every moment with you", "You are my favorite feeling",
         "Until the stars fall from the sky", "You are the reason I believe in love",
         "My heart beats only for you", "Love is you", "You are my forever", "I am yours, always",
         "Nothing compares to you", "My soul whispers your name", "Endless love, endless you",
         "With all my heart", "You are my home", "I choose you, every day",
         "Sweetheart, you are my world", "Your love is my gravity", "Every love song is about you",
         "Tenderly, forever yours", "Kiss me under the moonlight", "You are my happily ever after",
         "Wherever you are is my home", "Love finds us again and again"
   };
   private static final String[] FOCUS_ROMANCE_ZH = {
         "我爱你", "永远爱你", "你是我的一切", "此生只爱你", "心只为你跳动", "你是我心里的光",
         "余生请多指教", "爱你如初", "你是我最温柔的偏爱", "执子之手，与子偕老",
         "愿得一人心，白首不分离", "你是我的星辰大海", "我的心永远属于你", "爱你到永远",
         "有你在就是家", "与你共度余生", "你是我最美的遇见", "满心满眼都是你", "爱你没有期限",
         "愿与你岁岁年年", "心之所向，皆是你", "一见到你就心动", "你是我全部的浪漫",
         "世界很大，我只爱你", "陪伴是最长情的告白"
   };
   private static final String[] FOCUS_ROMANCE_JA = {
         "愛してる", "ずっと愛してる", "あなたが好き", "大好きだよ", "愛してるよ", "君のことが好き",
         "ずっとそばにいて", "あなたは私のすべて", "心から愛してる", "運命の人", "あなたに恋してる",
         "ずっと一緒にいよう", "愛は永遠に", "あなたのことが一番好き", "恋の始まり",
         "私の心はあなたのもの", "月がきれいですね", "会いたいよ", "ずっと大切にする",
         "あなたと歩む未来", "世界中で一番好き", "愛をありがとう", "何度でも恋に落ちる",
         "あなたは私の光", "二人でいる時間が一番幸せ", "永遠の愛を誓う", "君に恋してる",
         "愛してる、今日も明日も"
   };
   private static final String[] FOCUS_ROMANCE_PHRASES = buildRomancePhrases();
   private static final Typeface[] FOCUS_ROMANCE_TYPEFACES = {
         Typeface.create("serif", Typeface.ITALIC),
         Typeface.create("serif", Typeface.BOLD_ITALIC),
         Typeface.create("sans-serif", Typeface.NORMAL),
         Typeface.create("sans-serif-light", Typeface.ITALIC),
         Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC),
         Typeface.create("cursive", Typeface.NORMAL),
         Typeface.create("cursive", Typeface.BOLD_ITALIC),
         Typeface.create("monospace", Typeface.ITALIC)
   };

   private static String[] buildRomancePhrases() {
      ArrayList<String> phrases = new ArrayList<>(FOCUS_ROMANCE_EN.length + FOCUS_ROMANCE_ZH.length + FOCUS_ROMANCE_JA.length);
      Collections.addAll(phrases, FOCUS_ROMANCE_EN);
      Collections.addAll(phrases, FOCUS_ROMANCE_ZH);
      Collections.addAll(phrases, FOCUS_ROMANCE_JA);
      return phrases.toArray(new String[0]);
   }
   private static final int[] FOCUS_HEART_COLORS = {0xFFFF4D8D, 0xFFFF7EB3, 0xFFFF2F6E, 0xFFFFA6C9, 0xFFFF6F91};
   private static final int[] FOCUS_SPARKLE_COLORS = {0xFFFFD166, 0xFFFFE08A, 0xFFFFC03D, 0xFFFFF1B8};
   private static final int[] FOCUS_NOTE_COLORS = {0xFF7FD3FF, 0xFF5CB8FF, 0xFFB6E5FF};
   private static final int[] FOCUS_DROP_COLORS = {0xFF63C7FF, 0xFF8AD8FF, 0xFF3DA9F5};
   private static final int[] FOCUS_FIRE_COLORS = {0xFFFF7A45, 0xFFFFA34D, 0xFFFF5E3A};
   private static final long KARAOKE_TERMINAL_SCAN_MS = 360L;
   private static final long KARAOKE_SCROLL_COLLAPSE_GAP_MAX_MS = KARAOKE_TERMINAL_SCAN_MS * 2L;
   private static final int KARAOKE_SCROLL_COLLAPSE_MAX_SKIPPED_SOURCES = 2;
   private static final float KARAOKE_SCAN_FEATHER_TEXT_RATIO = 0.82F;
   private static final long KARAOKE_GLYPH_LIFT_MIN_DURATION_MS = 500L;
   private static final float KARAOKE_GLYPH_AVERAGE_DURATION_HEADROOM_RATIO = 1.20F;
   private static final long KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS = 900L;
   private static final float KARAOKE_GLYPH_LONG_NOTE_EXTRA_LIFT_DP = 4.5F;
   private static final float KARAOKE_GLYPH_LONG_NOTE_BOUNCE_DP = 1.0F;
   private static final float KARAOKE_GLYPH_LONG_NOTE_MAX_LIFT_MULTIPLIER = 2.5F;
   private static final float KARAOKE_GLYPH_LONG_NOTE_GLOW_INNER_RADIUS_DP = 3.2F;
   private static final float KARAOKE_GLYPH_LONG_NOTE_GLOW_OUTER_RADIUS_DP = 8.8F;
   private static final float KARAOKE_GLYPH_LONG_NOTE_VISUAL_PADDING_DP = 30.0F;
   private static final long KARAOKE_GLYPH_LONG_NOTE_GLOW_RISE_MAX_MS = 420L;
   private static final long KARAOKE_GLYPH_LONG_NOTE_FALL_MS = 360L;
   private static final long KARAOKE_GLYPH_LONG_NOTE_SETTLE_MS = 220L;
   /** A held word (two letters or more) rises whole, this much higher and with this much more rebound. */
   private static final float KARAOKE_WORD_LONG_NOTE_LIFT_SCALE = 1.2F;
   private static final int KARAOKE_GLYPH_LIFT_TRAILING_SOURCE_WINDOW = 3;
   private static final float ROW_RENDER_ALPHA_EPSILON = 0.003F;
   /** 行从熄灭回到可见的门槛，比熄灭门槛高，避免边界上每帧来回切可见性。 */
   private static final float ROW_RENDER_VISIBILITY_ENTER_ALPHA = 0.02F;
   private static final float ROW_RENDER_VIEWPORT_EXTRA_ROWS = 3.0F;
   private static final long PLAYBACK_VISUAL_SYNC_SNAP_MS = 120L;
   private static final long PLAYBACK_VISUAL_SYNC_MAX_STEP_MS = 24L;
   private static final float PLAYBACK_VISUAL_SYNC_CORRECTION_RATIO = 0.5F;
   private static final long KARAOKE_POSITION_BACKSTEP_TOLERANCE_MS = 420L;
   private static final long TIMED_LYRICS_IDLE_WAKE_MS = 1000L;
   // Same visual anchor as the old 270ms advance on the original lyrics curve.
   private static final float KARAOKE_SCROLL_SYNC_VISUAL_PROGRESS = 0.6241424F;
   private static final int KARAOKE_SCROLL_SYNC_SEARCH_STEPS = 20;
   private static final long TRANSLATION_PAIR_WINDOW_MS = 140L;
   private static final float NEXT_PREPARE_ALPHA = 0.6F;
   private static final float NEXT_PREPARE_WINDOW_RATIO = 0.5F;
   private static final float OUTGOING_ALPHA_DROP_RATIO = 0.62F;
   private static final float PASSED_SOURCE_MIN_SCALE = 0.5F;
   private static final long PRESENTATION_ENTER_DURATION_MS = 640L;
   private static final long PRESENTATION_EXIT_DURATION_MS = 360L;
   /** Share of the run over which later lines start after earlier ones. */
   private static final float PRESENTATION_STAGGER = 0.42F;
   private static final float PRESENTATION_OVERSHOOT = 0.9F;
   private static final float PRESENTATION_RISE_DP = 30.0F;
   private static final long NON_LYRIC_HINT_EARLY_MS = 140L;
   private static final long NON_LYRIC_HINT_SHOW_MS = 2200L;
   private static final long NON_LYRIC_HINT_FADE_MS = 260L;
   private static final float NON_LYRIC_HINT_ALPHA = 0.68F;
   private static final float NON_LYRIC_HINT_TEXT_SP = 14.0F;
   private static final float NON_LYRIC_HINT_WEIGHT_DP = 0.18F;
   private static final float NON_LYRIC_HINT_TOP_OFFSET_DP = 6.0F;
   private static final float NON_LYRIC_HINT_EDGE_PAD_DP = 1.4F;
   private static final String[] PERFORMER_METADATA_HEAD_KEYWORDS = new String[]{
         "词", "作词", "填词", "词作者", "词曲", "歌词", "曲", "作曲", "曲作者",
         "编曲", "配器", "歌手", "演唱", "演唱者", "制作", "制作人",
         "监制", "混音", "母带", "录音", "录音师", "和声编写", "和声设计", "声乐指导",
         "原唱", "翻唱", "出品", "发行", "版权", "鸣谢", "题字", "封面", "摄影",
         "lyrics", "lyricist", "writtenby", "composer", "composedby", "arranger",
         "arrangedby", "producer", "producedby", "executiveproducer", "mix", "mixing",
         "mixedby", "master", "mastering", "masteredby", "recording", "recordedby",
         "engineer", "vocalproducer", "vocals", "vocal", "singer", "artist", "performer",
         "performedby", "copyright"
   };
   private static final String[] PERFORMER_SECTION_HEAD_KEYWORDS = new String[]{
         "主歌", "副歌", "前奏", "间奏", "尾奏", "桥段", "导歌", "念白", "对白",
         "verse", "preverse", "bridge", "hook", "intro", "interlude", "outro",
         "refrain", "part", "section", "spoken", "dialogue"
   };
   private static final float TOUCH_PRESS_CARD_CONTENT_MARGIN_DP = 3.0F;
   private static final float TOUCH_PRESS_CARD_HORIZONTAL_PAD_DP = 14.0F;
   private static final float TOUCH_PRESS_CARD_TOP_PAD_DP = 8.0F;
   private static final float TOUCH_PRESS_CARD_BOTTOM_PAD_DP = 9.0F;
   private static final float TOUCH_PRESS_CARD_CORNER_DP = 18.0F;
   private static final float TOUCH_PRESS_ROW_SINK_DP = 1.8F;
   private static final float KARAOKE_GLYPH_REST_OFFSET_DP = 2.0F;
   private static final long TOUCH_PRESS_IN_DURATION_MS = 135L;
   private static final long TOUCH_PRESS_OUT_DURATION_MS = 170L;
   private static final float ROW_BLUR_STEP_DP = 1.15F;
   private static final float ROW_BLUR_MAX_DP = 8.5F;
   private static final float ROW_BLUR_BOUNDS_OVERFLOW_RATIO = 3.0F;
   private static final int BLUR_VIEWPORT_EXTRA_ROWS = 2;
   private static final int BLUR_DYNAMIC_SOURCE_RADIUS = 1;
   private static final float MAIN_WEIGHT_STRENGTH_DP = 0.85F;
   private static final float TRANSLATION_WEIGHT_STRENGTH_DP = 0.0F;
   private static final float EDGE_FADE_TOP_DP = 26.0F;
   private static final float EDGE_FADE_BOTTOM_DP = 50.0F;
   private static final long INTRO_PREP_MIN_IDLE_START_MS = 10000L;
   private static final long INTRO_PREP_MIN_IDLE_MID_MS = 25000L;
   private static final long INTRO_PREP_COUNTDOWN_MS = 4000L;
   private static final long TRANSLATION_TOGGLE_ANIM_MS = 500L;
   private static final long TRANSLATION_TOGGLE_ROW_STAGGER_MS = 0L;
   private static final float INTRO_PREP_FINAL_SCALE_BOOST = 0.17F;
   private static final long INTRO_PREP_FINAL_WINDOW_MIN_MS = 900L;
   private static final long INTRO_PREP_FINAL_WINDOW_MAX_MS = 1600L;
   private static final long PREP_REVEAL_LEAD_MS = TRACK_SCROLL_ANIM_MS;
   private static final float INTRO_PREP_DOT_BASE_SCALE = 0.6F;
   private static final float INTRO_PREP_DOT_REST_BLUR_DP = 5.0F;
   private static final float INTRO_PREP_DOT_WAVE_SCALE = 0.06F;
   private static final float INTRO_PREP_DOT_ACTIVE_BOOST = 0.1F;
   private static final float INTRO_PREP_DOT_IDLE_ALPHA_BASE = 0.16F;
   private static final float INTRO_PREP_DOT_IDLE_ALPHA_WAVE = 0.08F;
   private static final float INTRO_PREP_FINAL_VANISH_SCALE = 0.05F;
   private static final float INTRO_PREP_FINAL_LIFT_PX = 2.2F;
   private static final String[] NON_LYRIC_HEAD_KEYWORDS;
   private static final String[] NON_LYRIC_PHRASE_KEYWORDS;
   private final FrameLayout trackContainer;
   private final PressedRowCardView pressedRowCardView;
   private final SPText nonLyricHintView;
   private final List<TimedLine> timedLines;
   private final List<TimedLine> timedNonLyricLines;
   private final List<String> timedTranslations;
   private final List<KaraokeTimeline> timedTranslationTimelines;
   private final List<String> plainLines;
   private final List<String> plainTranslations;
   private final List<RowHolder> rowHolders;
   private final List<SourceGroup> sourceGroups;
   /** The groups of {@link #sourceGroups} with a prep countdown, in the same order. */
   private final List<SourceGroup> prepSourceGroups;
   private final ArrayList<CharRowFrame> mainRowPool;
   private final ArrayList<CharRowFrame> translationRowPool;
   private final ArrayList<RowHolder> lagTrackedRows;
   /** The rows' lag behind the track (see clearRowLagAnimations and below). */
   private LyricLagChain lagChain;
   private boolean lagChainRunning;
   private long lagChainLastStepNs;
   private float[] lagChainTops = new float[0];
   private int[] lagChainSources = new int[0];
   private final android.view.ViewTreeObserver.OnPreDrawListener lagChainPreDraw = this::stepLagChain;
   private final ExecutorService lyricsParseExecutor;
   private final Handler lyricsMainHandler;
   private boolean tickerEnabled;
   private boolean compactPlaybackClockEnabled;
   private boolean compactSnapshotOnly;
   private boolean playbackRunning;
   private boolean disableBlurForCurrentContent;
   private boolean lyricsDepthBlurEnabled;
   private boolean forceDisableRowBlur;
   private boolean progressScrubbingActive;
   private boolean introPrepEligible;
   private boolean translationVisible;
   private float translationVisibilityProgress;
   private boolean hasTranslationContent;
   private boolean lastDispatchedHasTranslationContent;
   private boolean lastDispatchedTranslationVisible;
   @Nullable
   private OnTranslationStateChangeListener translationStateChangeListener;
   @Nullable
   private OnRowsReadyListener rowsReadyListener;
   @Nullable
   private Runnable lyricsErrorListener;
   @Nullable
   private OnLyricSeekListener lyricSeekListener;
   private Runnable blankTapListener;
   private long reportedPlaybackPositionMs;
   private long reportedUptimeMs;
   private float reportedPlaybackSpeed;
   /** 视觉时间的记忆：播放中只前进，倒退只在真正 seek（positionDiscontinuity）时允许。 */
   private long lastVisualPositionMs = Long.MIN_VALUE;
   private long lyricsParseToken;
   private boolean lyricsParseInFlight;
   @NonNull
   private String lyricsSourceText;
   @Nullable
   private String currentNonLyricHintText;
   private boolean manualScrollAllowedForCurrentContent;
   private int activeTextColor;
   private int inactiveTextColor;
   private boolean monetRainbowEnabled;
   private boolean monetRainbowPerChar = true;
   @Nullable
   private int[] monetRainbowPalette;
   private int monetRainbowBase;
   @Nullable
   private int[] monetLineOrdinalsCache;
   /** 用户自定义的已唱歌词色，0 表示跟主题。只作用于歌词行，不碰歌名歌手。 */
   private int customLyricColor;
   /** 用户自定义的未唱歌词色，0 表示跟已唱同色（只淡下去）。 */
   private int customPendingColor;
   private boolean darkMode;
   private boolean hdrHighlightEnabled;
   private float hdrWhiteRatio;
   private int contentHeightPx;
   private final int touchSlopPx;
   private final float clickMoveCancelPx;
   private boolean wideAnchorMode;
   /**
    * Settings → lyrics: the sung line rests in the middle instead of near the top, and the lines
    * it has passed stay (fading with distance like the ones ahead) instead of leaving.
    */
   private boolean centerAnchor;
   /** Highest the sung line sits in a wide column, as a share of its height. */
   private float wideAnchorShare;

   /** Which orientation the text sizes below were chosen for. */
   private boolean sizedForPhoneLandscape;
   /** Size, weight and delay chosen in Settings → lyrics; rows are rebuilt when size or weight change. */
   private LyricsStyleStore lyricsStyleStore;
   private final LyricsStyleStore.Listener lyricsStyleListener = store -> this.applyLyricsStyle();
   private android.graphics.Typeface lyricsTypeface;
   private float lyricsSizeScale = 1.0F;
   /** The lyrics run this much behind the song (ahead when negative). */
   private long lyricsDelayMs;
   private boolean lyricsStyleRebuildPosted;
   private boolean lyricsStyleRebuildPending;
   private boolean monetManagedSizing;
   private boolean monetLandscape;
   /** 紫金歌词：唱到的字是岚紫，没唱到的是谷金，交界那一段逐字渐变。 */
   private boolean duoToneLyrics;
   private int duoRevealedColor = 0xFF967FA9;
   private int duoPendingColor = 0xFFDFAE54;
   private boolean monetMetricsPending;
   private final Runnable lyricsStyleRebuild = () -> {
      this.lyricsStyleRebuildPosted = false;
      this.rebuildForTextStyle();
   };

   @Override
   protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
      super.onConfigurationChanged(newConfig);
      // The Rust viewport supplies both the width and type metrics in one layout pass.
      if (this.monetManagedSizing) return;
      boolean phoneLandscape = isPhoneLandscape(this.getContext()) || this.compactSizing;
      if (phoneLandscape == this.sizedForPhoneLandscape) return;
      this.sizedForPhoneLandscape = phoneLandscape;
      this.applyTextSizes(phoneLandscape);
      this.rebuildForTextStyle();
   }

   /** The Pad's narrow side panel: the step smaller sizes of a phone turned sideways, always. */
   private boolean compactSizing;

   public void setCompactSizing(boolean compact) {
      if (this.compactSizing == compact) return;
      this.compactSizing = compact;
      boolean sized = isPhoneLandscape(this.getContext()) || compact;
      if (sized == this.sizedForPhoneLandscape) return;
      this.sizedForPhoneLandscape = sized;
      this.applyTextSizes(sized);
      this.rebuildForTextStyle();
   }

   /** The text sizes for this orientation, scaled as chosen in Settings. */
   private void applyTextSizes(boolean phoneLandscape) {
      float scale = this.lyricsSizeScale;
      this.charTextPx = this.sp((phoneLandscape ? 22.0F : 27.0F) * scale);
      this.translationCharTextPx = this.sp((phoneLandscape ? 15.0F : 18.0F) * scale);
      this.wideAnchorShare = phoneLandscape ? 0.20F : 0.30F;
      this.rowHeightPx = Math.max(1, Math.round(this.charTextPx * 1.3F));
      this.translationRowHeightPx = Math.max(1, Math.round(this.translationCharTextPx * 1.25F));
      this.blurViewportExtraPx = (float)(Math.max(this.rowHeightPx, this.translationRowHeightPx) * 2);
      // Between lines: a little more air, except on a phone turned sideways where room is short.
      this.sentenceGapPx = Math.max(0, Math.round(this.dpF(phoneLandscape ? 35.0F : 42.0F)));
      this.wrapMeasurePaint.setTextSize(this.charTextPx);
      this.wrapMeasurePaint.setTypeface(this.lyricsTypeface);
   }

   /** Rows (and pooled ones) carry the old size and font: drop them and lay the lyrics out again. */
   private void rebuildForTextStyle() {
      this.lyricsStyleRebuildPending = false;
      if (this.lyricsStyleRebuildPosted) {
         this.removeCallbacks(this.lyricsStyleRebuild);
         this.lyricsStyleRebuildPosted = false;
      }
      this.recycleRowHoldersToPool();
      this.rowHolders.clear();
      this.mainRowPool.clear();
      this.translationRowPool.clear();
      this.rebuildRows();
      this.requestLayout();
      this.invalidate();
   }

   /** A size or font change that waited while nothing showed: done once something will. */
   private void rebuildForTextStyleIfPending(boolean showing) {
      if (!this.lyricsStyleRebuildPending || !showing || !this.isAttachedToWindow()) return;
      this.lyricsStyleRebuildPending = false;
      this.rebuildForTextStyle();
   }

   /** The sung line rests in the middle in rainbow mode, with finished lines kept above it. */
   private boolean usesCenterAnchorRail() {
      return this.centerAnchor || this.monetRainbowEnabled;
   }

   /** Rainbow mode snaps between centred lines instead of running a 920 ms track scroll. */
   private boolean usesFixedCenterRainbowRail() {
      return this.monetRainbowEnabled;
   }

   /** Takes up what Settings → lyrics says now: the delay at once, size and weight by a rebuild. */
   private void applyLyricsStyle() {
      LyricsStyleStore store = this.lyricsStyleStore;
      if (store == null) return;
      if (this.lagChain != null) this.lagChain.setGain(store.getPullScale());
      this.setCenterAnchor(store.isCenterAnchor());
      long delayMs = store.getDelayMs();
      if (delayMs != this.lyricsDelayMs) {
         // The clock the lines follow moves by the difference, at once.
         long now = SystemClock.uptimeMillis();
         long shown = this.resolveRenderPositionMs(now);
         this.reportedPlaybackPositionMs = Math.max(0L, shown + this.lyricsDelayMs - delayMs);
         this.reportedUptimeMs = now;
         this.lyricsDelayMs = delayMs;
         this.clearTimedVisualProgressState();
         if (this.tickerEnabled && !this.manualScrollActive) {
            this.resolveAndApplyActiveSource(this.progressScrubbingActive);
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }
      }
      android.graphics.Typeface typeface = store.getTypeface();
      float scale = store.getSizeScale();
      if (typeface != this.lyricsTypeface || Math.abs(scale - this.lyricsSizeScale) > 0.001F) {
         this.lyricsTypeface = typeface;
         this.lyricsSizeScale = scale;
         this.applyTextSizes(this.sizedForPhoneLandscape);
         if (!this.tickerEnabled && !this.compactPlaybackClockEnabled) {
            // Nothing of the lyrics is showing (Settings is in front): the rebuild waits until
            // they are, instead of costing a hitch now.
            this.lyricsStyleRebuildPending = true;
         } else if (!this.lyricsStyleRebuildPosted) {
            this.lyricsStyleRebuildPosted = true;
            this.postOnAnimation(this.lyricsStyleRebuild);
         }
      }
   }

   private static boolean isPhoneLandscape(@NonNull Context context) {
      android.content.res.Configuration configuration = context.getResources().getConfiguration();
      return configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            && configuration.smallestScreenWidthDp > 0
            && configuration.smallestScreenWidthDp < 600;
   }
   private boolean manualScrollActive;
   private boolean manualScrollDragging;
   private boolean manualTouchCaughtFling;
   private boolean manualTouchMovedBeyondSlop;
   private boolean manualScrollFlinging;
   private boolean manualScrollNoBlur;
   private boolean manualScrollResumePending;
   /** A finger is on the lyrics: browsing does not end while it stays there. */
   private boolean manualTouchDown;
   private int manualPressedSourceIndex;
   private int pressedFeedbackSourceIndex;
   private float pressedFeedbackProgress;
   private float manualDownX;
   private float manualDownY;
   private float manualLastY;
   private float manualDownTrackY;
   private final OverScroller manualScrollScroller;
   @Nullable
   private VelocityTracker manualVelocityTracker;
   private final Runnable manualScrollFlingRunnable;
   @Nullable
   private ValueAnimator pressedFeedbackAnimator;
   private final Runnable manualScrollResumeRunnable;
   private final int minFlingVelocityPx;
   private final int maxFlingVelocityPx;
   private int activeSourceIndex;
   private int visualSourceIndex;
   private int rowLagAnimToken;
   private boolean sourceAlphaTransitionActive;
   private int sourceAlphaTransitionFrom;
   private int sourceAlphaTransitionTo;
   private float sourceAlphaTransitionProgress;
   private float sourceAlphaTransitionOutgoingStart;
   private float sourceAlphaTransitionIncomingStart;
   private int rowHeightPx;
   private int translationRowHeightPx;
   private int sentenceGapPx;
   private final int wrapRowGapPx;
   private final int translationWrapRowGapPx;
   private final int translationTopGapPx;
   private float charTextPx;
   private float translationCharTextPx;
   private final float rowRightReservePx;
   private final int trackEdgeSpacerPx;
   private final float rowBlurStepPx;
   private final float rowBlurMaxPx;
   private final int rowBlurBoundsOverflowPx;
   private float blurViewportExtraPx;
   private final float blurRadiusQuantizePx;
   private final float mainWeightStrengthPx;
   private final float translationWeightStrengthPx;
   private final float glyphEdgePaddingPx;
   private final float introPrepDotRestBlurPx;
   private final float edgeFadeTopPx;
   private final float edgeFadeBottomPx;
   private final float nonLyricHintTopOffsetPx;
   private final float touchPressCardHorizontalPadPx;
   private final float touchPressCardContentMarginPx;
   private final float touchPressCardTopPadPx;
   private final float touchPressCardBottomPadPx;
   private final float touchPressCardCornerPx;
   private final float touchPressRowSinkPx;
   private final float karaokeGlyphRestOffsetPx;
   private final float karaokeGlyphLongNoteExtraLiftPx;
   private final float karaokeGlyphLongNoteBouncePx;
   private final float karaokeGlyphLongNoteGlowInnerRadiusPx;
   private final float karaokeGlyphLongNoteGlowOuterRadiusPx;
   private final TextPaint wrapMeasurePaint;
   private int lastWrapWidthPx;
   private int lastRowsMeasureWidthPx;
   private boolean timedLyricsFrameLoopActive;
   private boolean timedLyricsFrameDispatching;
   private long timedLyricsFrameDueUptimeMs;
   private Runnable timedLyricsFrameRunnable;
   /**
    * 本帧统一的时间基准。同一帧里 trackContainer、逐字高亮、lag 弹簧、模糊半径全都查这一个值：
    * 以前它们各自取 uptimeMillis，同一帧里能差出 0～1ms，动画步长就互相错开，画面上表现为
    * 整块文字在极为轻微地抖。现在每帧只算一次。
    */
   private long frameRenderPositionMs = Long.MIN_VALUE;
   private final android.view.Choreographer.FrameCallback timedLyricsFrameCallback = frameTimeNanos -> {
      this.timedLyricsFrameCallbackQueued = false;
      this.frameRenderPositionMs = this.resolveRenderPositionMsLive();
      this.timedLyricsFrameRunnable.run();
   };
   private boolean timedLyricsFrameCallbackQueued;
   private float presentationProgress = 1.0F;
   private float presentationTarget = 1.0F;
   @Nullable
   private ValueAnimator presentationAnimator;
   @Nullable
   private Runnable presentationEndAction;
   private float presentationRisePx;
   @Nullable
   private ValueAnimator trackAnimator;
   /** Scroll-only pre-roll into the next line; highlight stays on the current line until its stamp. */
   @Nullable
   private ValueAnimator preScrollAnimator;
   private int preScrollTarget = -1;
   /** Hands the highlight to the next sung line while the lyrics are browsed (track left alone). */
   @Nullable
   private ValueAnimator browseHandoffAnimator;
   private int browseHandoffTargetSource = -1;
   private float trackScrollVelocityPxPerMs;
   private float trackScrollLastSampleY;
   private long trackScrollLastSampleUptimeMs;
   @Nullable
   private ValueAnimator visualHandoffCancelledTrackAnimator;
   @Nullable
   private LagSession activeLagSession;
   @Nullable
   private ValueAnimator translationToggleAnimator;
   private int translationToggleToken;
   @NonNull
   private int[] translationIndexByHolder;
   @NonNull
   private int[] translationSourceByIndex;
   @NonNull
   private float[] translationRowProgress;
   /** Last motion end already baked into the finished state of a trailing karaoke line. */
   @NonNull
   private long[] karaokeFinalizedMotionEndMs = new long[0];
   @Nullable
   private FocusSpec[] focusSpecs = new FocusSpec[0];
   @NonNull
   private boolean[] focusResolved = new boolean[0];
   @Nullable
   private LyricGlyphRun pulsedFocusRun = null;
   @Nullable
   private LyricFocusOverlayView focusOverlay;
   private boolean focusOverlayWasActive;
   private int lastFocusDirtyLeft;
   private int lastFocusDirtyTop;
   private int lastFocusDirtyRight;
   private int lastFocusDirtyBottom;
   private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
   private final Paint focusTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
   private final Path focusPath = new Path();
   private final RectF focusRect = new RectF();
   private long appliedFocusGeometrySignature;
   private long translationGeometryVersion;
   private int geometryRowHeight = -1, geometryWrapGap = -1;
   private int geometryTranslationHeight = -1, geometryTranslationTopGap = -1;
   private int geometryTranslationWrapGap = -1, geometrySentenceGap = -1;
   private final Interpolator translationToggleInterpolator;
   private final Interpolator trackScrollInterpolator;
   private final long karaokeScrollCurveAdvanceMs;

   public NowPlayingLyricsTickerView(@NonNull Context context) {
      this(context, (AttributeSet)null);
   }

   public NowPlayingLyricsTickerView(@NonNull Context context, @Nullable AttributeSet attrs) {
      this(context, attrs, 0);
   }

   public NowPlayingLyricsTickerView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
      super(context, attrs, defStyleAttr);
      this.timedLines = new ArrayList<>();
      this.timedNonLyricLines = new ArrayList<>();
      this.timedTranslations = new ArrayList<>();
      this.timedTranslationTimelines = new ArrayList<>();
      this.plainLines = new ArrayList<>();
      this.plainTranslations = new ArrayList<>();
      this.rowHolders = new ArrayList<>();
      this.sourceGroups = new ArrayList<>();
      this.prepSourceGroups = new ArrayList<>();
      this.mainRowPool = new ArrayList<>();
      this.translationRowPool = new ArrayList<>();
      this.lagTrackedRows = new ArrayList<>();
      this.lyricsParseExecutor = createLyricsParseExecutor();
      this.lyricsMainHandler = new Handler(Looper.getMainLooper());
      this.tickerEnabled = false;
      this.compactPlaybackClockEnabled = false;
      this.compactSnapshotOnly = false;
      this.playbackRunning = false;
      this.disableBlurForCurrentContent = false;
      this.lyricsDepthBlurEnabled = true;
      this.forceDisableRowBlur = false;
      this.progressScrubbingActive = false;
      this.syncPassedReveal();
      this.introPrepEligible = false;
      this.translationVisible = true;
      this.translationVisibilityProgress = 1.0F;
      this.hasTranslationContent = false;
      this.lastDispatchedHasTranslationContent = false;
      this.lastDispatchedTranslationVisible = true;
      this.reportedPlaybackPositionMs = 0L;
      this.reportedUptimeMs = 0L;
      this.reportedPlaybackSpeed = 1.0F;
      this.lyricsParseToken = 0L;
      this.lyricsParseInFlight = false;
      this.lyricsSourceText = "";
      this.currentNonLyricHintText = null;
      this.manualScrollAllowedForCurrentContent = false;
      this.darkMode = false;
      this.hdrHighlightEnabled = false;
      this.hdrWhiteRatio = 1.0F;
      this.contentHeightPx = 1;
      this.wideAnchorMode = false;
      this.manualScrollActive = false;
      this.syncPassedReveal();
      this.manualScrollDragging = false;
      this.manualScrollFlinging = false;
      this.manualScrollNoBlur = false;
      this.manualScrollResumePending = false;
      this.manualPressedSourceIndex = -1;
      this.pressedFeedbackSourceIndex = -1;
      this.pressedFeedbackProgress = 0.0F;
      this.manualDownX = 0.0F;
      this.manualDownY = 0.0F;
      this.manualLastY = 0.0F;
      this.manualDownTrackY = 0.0F;
      this.manualVelocityTracker = null;
      this.manualScrollFlingRunnable = new Runnable() {
         public void run() {
            NowPlayingLyricsTickerView.this.runManualScrollFlingFrame();
         }
      };
      this.manualScrollResumeRunnable = new Runnable() {
         public void run() {
            NowPlayingLyricsTickerView.this.manualScrollResumePending = false;
            NowPlayingLyricsTickerView.this.finishManualScrollPause();
         }
      };
      this.activeSourceIndex = -1;
      this.visualSourceIndex = -1;
      this.rowLagAnimToken = 0;
      this.sourceAlphaTransitionActive = false;
      this.sourceAlphaTransitionFrom = -1;
      this.sourceAlphaTransitionTo = -1;
      this.sourceAlphaTransitionProgress = 1.0F;
      this.sourceAlphaTransitionOutgoingStart = 1.0F;
      this.sourceAlphaTransitionIncomingStart = 0.6F;
      this.trackScrollVelocityPxPerMs = 0.0F;
      this.trackScrollLastSampleY = Float.NaN;
      this.trackScrollLastSampleUptimeMs = Long.MIN_VALUE;
      this.wrapMeasurePaint = com.lab.hv.util.AppFont.track(new TextPaint(1));
      this.lastWrapWidthPx = -1;
      this.lastRowsMeasureWidthPx = -1;
      this.timedLyricsFrameLoopActive = false;
      this.timedLyricsFrameDispatching = false;
      this.timedLyricsFrameDueUptimeMs = Long.MAX_VALUE;
      this.timedLyricsFrameRunnable = new Runnable() {
         public void run() {
            NowPlayingLyricsTickerView.this.timedLyricsFrameLoopActive = false;
            NowPlayingLyricsTickerView.this.timedLyricsFrameDueUptimeMs = Long.MAX_VALUE;
            // postDelayed 唤醒这条路不经过 Choreographer 回调，帧时间戳必须在这里自己刷新，
            // 否则本帧用的是上一次歌词帧留下的旧毫秒（见 resolveRenderPositionMs）。
            NowPlayingLyricsTickerView.this.frameRenderPositionMs = NowPlayingLyricsTickerView.this.resolveRenderPositionMsLive();
            if (NowPlayingLyricsTickerView.this.shouldScheduleTimedLyricsFrame()) {
               NowPlayingLyricsTickerView.this.timedLyricsFrameDispatching = true;

               try {
                  NowPlayingLyricsTickerView.this.resolveAndApplyActiveSource(false);
               } finally {
                  NowPlayingLyricsTickerView.this.timedLyricsFrameDispatching = false;
               }

               // No invalidate of this view here: every row, glyph and track change above
               // invalidates the view it changed. Invalidating the whole ticker damaged its full
               // bounds each frame, so every blurred row re-ran its blur at the display rate even
               // when only one karaoke glyph moved.
               NowPlayingLyricsTickerView.this.scheduleTimedLyricsFrameLoopIfNeeded();
            }
         }
      };
      this.translationToggleToken = 0;
      this.translationIndexByHolder = new int[0];
      this.translationSourceByIndex = new int[0];
      this.translationRowProgress = new float[0];
      this.appliedFocusGeometrySignature = Long.MIN_VALUE;
      this.translationToggleInterpolator = BezierControl.getBezierInterpolator(1);
      this.trackScrollInterpolator = BezierControl.getBezierInterpolator(7);
      this.karaokeScrollCurveAdvanceMs = this.resolveCurveSyncedScrollAdvanceMs();
      ViewConfiguration configuration = ViewConfiguration.get(context);
      this.touchSlopPx = configuration.getScaledTouchSlop();
      this.minFlingVelocityPx = configuration.getScaledMinimumFlingVelocity();
      this.maxFlingVelocityPx = configuration.getScaledMaximumFlingVelocity();
      this.manualScrollScroller = new OverScroller(context);
      this.clickMoveCancelPx = this.dpF(6.0F);
      this.setClickable(true);
      this.setClipChildren(true);
      this.setClipToPadding(true);
      // A phone turned sideways: a step smaller, so more lines fit. Rotation no longer rebuilds
      // this view, so onConfigurationChanged re-applies these when the orientation changes.
      boolean phoneLandscape = isPhoneLandscape(context);
      this.sizedForPhoneLandscape = phoneLandscape;
      this.lyricsStyleStore = LyricsStyleStore.get(context);
      this.lyricsTypeface = this.lyricsStyleStore.getTypeface();
      this.lyricsSizeScale = this.lyricsStyleStore.getSizeScale();
      this.lyricsDelayMs = this.lyricsStyleStore.getDelayMs();
      this.centerAnchor = this.lyricsStyleStore.isCenterAnchor();
      this.applyTextSizes(phoneLandscape);
      this.lagChain = new LyricLagChain((float)this.rowHeightPx);
      this.lagChain.setGain(this.lyricsStyleStore.getPullScale());
      this.wrapRowGapPx = Math.max(0, Math.round(this.dpF(1.5F)));
      this.translationWrapRowGapPx = Math.max(0, Math.round(this.dpF(1.3F)));
      this.translationTopGapPx = Math.max(0, Math.round(this.dpF(2.0F)));
      this.rowRightReservePx = this.dpF(25.0F);
      this.trackEdgeSpacerPx = Math.max(0, Math.round(this.dpF(300.0F)));
      this.rowBlurStepPx = this.dpF(1.15F);
      this.rowBlurMaxPx = this.dpF(8.5F);
      this.rowBlurBoundsOverflowPx = Math.max(0, (int)Math.ceil((double)(this.rowBlurMaxPx * ROW_BLUR_BOUNDS_OVERFLOW_RATIO)));
      this.blurViewportExtraPx = (float)(Math.max(this.rowHeightPx, this.translationRowHeightPx) * 2);
      this.blurRadiusQuantizePx = Math.max(0.08F, this.rowBlurStepPx * 0.05F);
      this.mainWeightStrengthPx = this.dpF(0.85F);
      this.translationWeightStrengthPx = this.dpF(0.0F);
      // Covers the maximum long-note lift plus the broad glow kernel. Keeping the blur fully
      // inside each glyph view prevents a rectangular edge from appearing at the view bounds.
      this.glyphEdgePaddingPx = this.dpF(KARAOKE_GLYPH_LONG_NOTE_VISUAL_PADDING_DP);
      this.introPrepDotRestBlurPx = this.dpF(5.0F);
      this.edgeFadeTopPx = this.dpF(26.0F);
      this.edgeFadeBottomPx = this.dpF(50.0F);
      this.nonLyricHintTopOffsetPx = this.dpF(6.0F);
      this.presentationRisePx = this.dpF(PRESENTATION_RISE_DP);
      this.touchPressCardContentMarginPx = this.dpF(3.0F);
      this.touchPressCardHorizontalPadPx = this.dpF(14.0F);
      this.touchPressCardTopPadPx = this.dpF(8.0F);
      this.touchPressCardBottomPadPx = this.dpF(9.0F);
      this.touchPressCardCornerPx = this.dpF(18.0F);
      this.touchPressRowSinkPx = this.dpF(1.8F);
      this.karaokeGlyphRestOffsetPx = this.dpF(KARAOKE_GLYPH_REST_OFFSET_DP);
      this.karaokeGlyphLongNoteExtraLiftPx = this.dpF(KARAOKE_GLYPH_LONG_NOTE_EXTRA_LIFT_DP);
      this.karaokeGlyphLongNoteBouncePx = this.dpF(KARAOKE_GLYPH_LONG_NOTE_BOUNCE_DP);
      this.karaokeGlyphLongNoteGlowInnerRadiusPx = this.dpF(KARAOKE_GLYPH_LONG_NOTE_GLOW_INNER_RADIUS_DP);
      this.karaokeGlyphLongNoteGlowOuterRadiusPx = this.dpF(KARAOKE_GLYPH_LONG_NOTE_GLOW_OUTER_RADIUS_DP);
      SPText.prewarmBlurMaskRadiusPx(this.karaokeGlyphLongNoteGlowInnerRadiusPx);
      SPText.prewarmBlurMaskRadiusPx(this.karaokeGlyphLongNoteGlowOuterRadiusPx);
      this.wrapMeasurePaint.setTextSize(this.charTextPx);
      this.prewarmRowBlurMasks();
      this.trackContainer = new RowTrackLayout(context);
      this.trackContainer.setClipChildren(false);
      this.trackContainer.setClipToPadding(false);
      this.pressedRowCardView = new PressedRowCardView(context, this.touchPressCardCornerPx);
      this.pressedRowCardView.setVisibility(4);
      this.trackContainer.addView(this.pressedRowCardView, new FrameLayout.LayoutParams(0, 0));
      this.addView(this.trackContainer, new FrameLayout.LayoutParams(-1, -2));
      this.nonLyricHintView = new SPText(context);
      this.nonLyricHintView.setTextSizePx(this.sp(14.0F));
      this.nonLyricHintView.setWeightStrengthPx(this.dpF(0.18F));
      this.nonLyricHintView.setEdgePaddingPx(this.dpF(1.4F));
      this.nonLyricHintView.setVisibility(8);
      this.nonLyricHintView.setAlpha(0.0F);
      this.addView(this.nonLyricHintView, new FrameLayout.LayoutParams(-2, -2));
      this.applyDarkMode(false);
   }

   @NonNull
   private static ExecutorService createLyricsParseExecutor() {
      AtomicInteger threadIndex = new AtomicInteger();
      ThreadFactory factory = (r) -> {
         Thread t = new Thread(() -> {
            Process.setThreadPriority(10);
            r.run();
         }, "lyrics-parse-" + threadIndex.incrementAndGet());
         t.setPriority(1);
         return t;
      };
      ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 12L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(1), factory, (r, e) -> {
         if (!e.isShutdown()) {
            e.getQueue().poll();

            try {
               e.execute(r);
            } catch (RejectedExecutionException var3) {
            }

         }
      });
      executor.allowCoreThreadTimeOut(true);
      return executor;
   }

   /** 紫金歌词：唱到的字岚紫、没唱到的字谷金（打开/关闭都会立刻重画）。 */
   public void setDuoToneLyrics(boolean enabled) {
      if (this.duoToneLyrics != enabled) {
         this.duoToneLyrics = enabled;
         this.refreshRowColors();
         this.invalidateLyricRows();
         this.invalidate();
      }
   }

   /**
    * 岚紫/谷金按主题归一：深色提亮、浅色压暗，两色在各自背景上都不过曝、也不发灰。
    * 归一目标分开给——金色本来就亮，压到紫色的目标值会变棕。
    */
   private static int duoShade(int rgb, float target) {
      float r = (rgb >> 16) & 0xFF;
      float g = (rgb >> 8) & 0xFF;
      float b = rgb & 0xFF;
      float luma = 0.299F * r + 0.587F * g + 0.114F * b;
      if (luma <= 0.0F) return rgb;
      float k = target / luma;
      if (k < 0.45F) k = 0.45F;
      if (k > 1.7F) k = 1.7F;
      int nr = Math.min(255, Math.round(r * k));
      int ng = Math.min(255, Math.round(g * k));
      int nb = Math.min(255, Math.round(b * k));
      return 0xFF000000 | (nr << 16) | (ng << 8) | nb;
   }

   /**
    * 紫金色是绘制期按行状态现算的（唱到的行岚紫、没唱的行谷金），基础字色并不会变，所以
    * setTextColor 的"颜色没变就早退"会把重绘也一起省掉。这里把每个行 view 直接标脏。
    */
   private void invalidateLyricRows() {
      for (int i = 0; i < this.rowHolders.size(); i++) {
         this.rowHolders.get(i).row.invalidate();
      }
   }

   public void applyDarkMode(boolean darkMode) {
      this.darkMode = darkMode;
      // 岚紫 RGB 150,127,169 / 谷金 RGB 223,174,84（图里那套水墨紫金）。
      this.duoRevealedColor = duoShade(0x967FA9, darkMode ? 208.0F : 118.0F);
      this.duoPendingColor = duoShade(0xDFAE54, darkMode ? 212.0F : 112.0F);
      this.karaokeStandbyAlpha = darkMode ? KARAOKE_STANDBY_ALPHA_DARK : KARAOKE_STANDBY_ALPHA_LIGHT;
      this.activeTextColor = this.customLyricColor != 0 ? this.customLyricColor : (darkMode ? -527380 : -15066598);
      this.inactiveTextColor = darkMode ? -1493699604 : -1944446438;
      int hintColor = darkMode ? -1191709716 : -1726342630;
      this.nonLyricHintView.setTextColorInt(hintColor);
      this.pressedRowCardView.setCardColor(darkMode ? this.withColorAlpha(-527380, 0.12F) : this.withColorAlpha(-15066598, 0.07F));
      this.refreshRowColors();
      if (this.duoToneLyrics) {
         this.invalidateLyricRows();
      }
   }

   /** 未唱行的基色：没单独设过就跟已唱色走。 */
   private int pendingBaseColor() {
      return this.customPendingColor != 0 ? this.customPendingColor : this.activeTextColor;
   }

   public void setCustomLyricColor(int activeArgb, int pendingArgb) {
      if (this.customLyricColor == activeArgb && this.customPendingColor == pendingArgb) {
         return;
      }
      this.customLyricColor = activeArgb;
      this.customPendingColor = pendingArgb;
      this.applyDarkMode(this.darkMode);
   }

   public void setHdrHighlightEnabled(boolean enabled, float whiteRatio) {
      boolean safeEnabled = enabled && VERSION.SDK_INT >= 29;
      float safeRatio = Math.max(1.0F, Math.min(2000.0F, whiteRatio));
      if (this.hdrHighlightEnabled != safeEnabled || !(Math.abs(this.hdrWhiteRatio - safeRatio) < 0.01F)) {
         this.hdrHighlightEnabled = safeEnabled;
         this.hdrWhiteRatio = safeRatio;
         this.refreshRowColors();
      }
   }

   public void setForceDisableRowBlur(boolean forceDisable) {
      if (this.forceDisableRowBlur != forceDisable) {
         this.forceDisableRowBlur = forceDisable;
         this.refreshRowColors();
      }
   }

   public void setLyricsDepthBlurEnabled(boolean enabled) {
      if (this.lyricsDepthBlurEnabled != enabled) {
         this.lyricsDepthBlurEnabled = enabled;
         this.refreshRowColors();
         if (!enabled) {
            this.refreshRowBlurState();
         }

         this.invalidate();
      }
   }

   public void setProgressScrubbingActive(boolean active) {
      if (this.progressScrubbingActive != active) {
	         this.progressScrubbingActive = active;
	         this.syncPassedReveal();
	         if (this.progressScrubbingActive) {
	            this.finishBrowseHandoff();
	            this.cancelScheduledManualScrollResume();
	            this.stopManualScrollFling();
	            this.stopTrackAnimator();
	            this.clearSourceAlphaTransition();
	            this.clearRowLagAnimations();
	            this.stopTimedLyricsFrameLoop();
	         } else if (this.manualScrollActive && this.playbackRunning) {
	            this.scheduleManualScrollResume();
	         }

         this.reportedUptimeMs = SystemClock.uptimeMillis();
         if (!this.tickerEnabled) {
            long renderPositionMs = this.resolveRenderPositionMs();
            this.refreshRowColors();
            this.refreshRowAlphaState(renderPositionMs);
            this.refreshPrepCountdownRows(renderPositionMs);
         } else {
            this.resolveAndApplyActiveSource(true);
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }
      }
   }

   /** Folia already parsed its provider's lyrics, including the independently supplied translation. */
   public void setMonetLines(@NonNull List<top.izuna.yuling.bridge.MonetTickerLine> source) {
      long token = ++this.lyricsParseToken;
      this.lyricsParseInFlight = true;
      this.lyricsParseExecutor.execute(() -> {
         try {
            List<TimedLine> lines = new ArrayList<>(source.size());
            List<String> translations = new ArrayList<>(source.size());
            List<KaraokeTimeline> subtitles = new ArrayList<>(source.size());
            for (top.izuna.yuling.bridge.MonetTickerLine line : source) {
               List<Long> times = line.getWordTimes();
               List<Integer> ends = line.getWordEnds();
               List<Long> endTimes = line.getWordEndTimesMs();
               KaraokeTimeline timeline = buildKaraokeTimeline(times, ends, endTimes, line.getText());
               if (times.size() == 1 && ends.size() == 1 && ends.get(0) > 0) {
                  long tokenEnd = endTimes.size() == 1 && endTimes.get(0) > times.get(0)
                        ? endTimes.get(0) : line.getEndMs();
                  timeline = buildKaraokeTimelineWithTextShape(new long[]{times.get(0)},
                        new int[]{ends.get(0)}, new long[]{tokenEnd}, line.getText().codePoints().toArray());
               }
               if (timeline == null) {
                  // Fallback for lines whose word stamps collapsed into one scan cell: never drop
                  // the timeline, otherwise the whole line would jump straight to full colour the
                  // moment it becomes active instead of being sung in.
                  int codePointCount = line.getText() != null ? line.getText().codePointCount(0, line.getText().length()) : 0;
                  if (codePointCount > 0) {
                     long fallbackStart = Math.max(0L, line.getStartMs());
                     long fallbackEnd = line.getEndMs();
                     if (fallbackEnd <= fallbackStart) fallbackEnd = line.getLineEndMs();
                     if (fallbackEnd <= fallbackStart) {
                        fallbackEnd = fallbackStart + Math.max(900L, Math.min(6000L, codePointCount * 240L));
                     }
                     timeline = buildKaraokeTimelineWithTextShape(new long[]{fallbackStart},
                           new int[]{codePointCount}, new long[]{fallbackEnd},
                           line.getText().codePoints().toArray());
                  }
               }
               if (timeline != null) {
                  long lineEndMs = line.getLineEndMs();
                  if (lineEndMs <= 0L) lineEndMs = line.getEndMs();
                  timeline.terminalEndMs = lineEndMs;
               }
               // Stay on the previous line until the first word of the next line is actually
               // sung. Song formats often stamp the line header a little before the vocal
               // enters; activating on the header made the new row change colour too early.
               long visualStartMs = line.getStartMs();
               if (timeline != null && timeline.tokenTimeMs.length > 0
                     && timeline.tokenTimeMs[0] > visualStartMs) {
                  visualStartMs = timeline.tokenTimeMs[0];
               }
               lines.add(new TimedLine(visualStartMs, line.getText(), false, -1L, timeline));
               String translation = line.getTranslation();
               translations.add(translation);
               subtitles.add(timeline == null || TextUtils.isEmpty(translation) ? null
                     : buildMappedTranslationKaraokeTimeline(timeline, translation));
            }
            ParsedLyricsData parsed = new ParsedLyricsData(lines, Collections.emptyList(), translations,
                  subtitles, Collections.emptyList(), Collections.emptyList());
            this.lyricsMainHandler.post(() -> {
               if (this.lyricsParseToken != token) return;
               this.lyricsParseInFlight = false;
               this.disableBlurForCurrentContent = lines.isEmpty();
               try {
                  this.applyParsedLyricsData(parsed);
               } catch (RuntimeException error) {
                  this.failMonetLines(token, error);
               }
            });
         } catch (RuntimeException error) {
            this.lyricsMainHandler.post(() -> this.failMonetLines(token, error));
         }
      });
   }

   private void failMonetLines(long token, RuntimeException error) {
      if (this.lyricsParseToken != token) return;
      this.lyricsParseInFlight = false;
      ++this.rowBuildGeneration;
      this.rowBuildActive = false;
      this.rowBuildOnPrepared = null;
      android.view.Choreographer.getInstance().removeFrameCallback(this.rowBuildFrame);
      android.util.Log.w("FoliaLyrics", "Could not prepare lyric rows", error);
      if (this.lyricsErrorListener != null) this.lyricsErrorListener.run();
   }

   /**
    * Rainbow lyric colouring for the Monet style. Unreached lines and unreached characters are
    * white; colour only arrives as playback reaches it.
    * <ul>
    *   <li>perChar: each character turns to the next palette hue as the karaoke scan reaches it.</li>
    *   <li>!perChar (line by line): the whole active line shares one hue from baseIndex and turns
    *       white once the next line becomes active.</li>
    * </ul>
    * Consecutive songs continue where the previous one stopped.
    */
   public void setMonetRainbow(boolean enabled, @Nullable int[] palette, int baseIndex, boolean perChar) {
      boolean nextEnabled = enabled && palette != null && palette.length > 0;
      int nextBase = nextEnabled ? ((baseIndex % palette.length) + palette.length) % palette.length : 0;
      boolean nextPerChar = nextEnabled && perChar;
      if (this.monetRainbowEnabled == nextEnabled && this.monetRainbowBase == nextBase
            && this.monetRainbowPerChar == nextPerChar
            && (!nextEnabled || java.util.Arrays.equals(this.monetRainbowPalette, palette))) {
         return;
      }
      boolean fixedCenterBefore = this.monetRainbowEnabled;
      this.monetRainbowEnabled = nextEnabled;
      this.monetRainbowPalette = nextEnabled ? palette : null;
      this.monetRainbowBase = nextBase;
      this.monetRainbowPerChar = nextPerChar;
      this.refreshRowColors();
      if (fixedCenterBefore != nextEnabled) {
         this.applyMonetRainbowRailModeChange();
      }
   }

   /**
    * The rainbow lyric rail keeps the active line in the middle with finished lines above it.
    * Switching the mode while rows are on screen has to recentre the rail immediately instead of
    * leaving the rows at the old anchor or waiting for a scroll animation to finish.
    */
   private void applyMonetRainbowRailModeChange() {
      if (this.rowBuildActive || this.rowHolders.isEmpty()) {
         return;
      }
      if (this.monetRainbowEnabled) {
         this.stopTrackAnimator();
         this.clearRowLagAnimations();
         this.clearSourceAlphaTransition();
      }
      this.appliedFocusGeometrySignature = Long.MIN_VALUE;
      this.refreshRowAlphaState(this.resolveRenderPositionMs());
      this.refreshRowContentPresentationScale();
      if (!this.manualScrollActive) {
         this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
      } else {
         this.trackContainer.setTranslationY(this.clampTrackTranslationY(this.trackContainer.getTranslationY()));
      }
      this.refreshRowEdgeFadeState();
      this.invalidate();
   }

   /** Default lyric text colour: pure white while Monet rainbow is on, theme ink otherwise. */
   private int monetBaseTextColor() {
      return this.monetRainbowEnabled ? 0xFFFFFFFF : this.activeTextColor;
   }

   /**
    * Unscanned part of the active line in rainbow mode: pure white in both light and dark
    * themes (the user's requested active suffix colour).
    */
   private int monetRainbowActiveWaitingColor() {
      return 0xFFFFFFFF;
   }

   /**
    * Waiting rows after the active line: white on the dark stage, light grey in light mode.
    */
   private int monetRainbowWaitingRowColor() {
      return this.darkMode ? 0xFFFFFFFF : MONET_RAINBOW_LIGHT_WAITING_COLOR;
   }

   /** Palette index of the first visible glyph of a row; -1 when rainbow colouring is off. */
   private int monetRowRainbowStart(int sourceIndex, int lineCodePointStart, boolean translation) {
      if (!this.monetRainbowEnabled || this.monetRainbowPalette == null || this.monetRainbowPalette.length == 0) {
         return -1;
      }
      int ordinal;
      if (this.monetRainbowPerChar) {
         int[] starts = this.monetLineStartOrdinals();
         ordinal = sourceIndex >= 0 && sourceIndex < starts.length ? starts[sourceIndex] : 0;
         if (lineCodePointStart > 0) {
            String rowText = null;
            if (translation) {
               if (sourceIndex >= 0 && sourceIndex < this.timedTranslations.size()) {
                  rowText = this.timedTranslations.get(sourceIndex);
               }
            } else if (sourceIndex >= 0 && sourceIndex < this.timedLines.size()) {
               rowText = ((TimedLine)this.timedLines.get(sourceIndex)).text;
            }
            ordinal += countVisibleCodePointsBefore(rowText, lineCodePointStart);
         }
      } else {
         // Line by line: consecutive real lyric lines take consecutive palette entries.
         ordinal = this.monetRealLineIndex(sourceIndex);
      }
      int length = this.monetRainbowPalette.length;
      return ((this.monetRainbowBase + ordinal) % length + length) % length;
   }

   /**
    * Per-character palette indices for a translation row, mapped proportionally onto the main
    * line's visible characters. The translation timeline is built from the same token times with
    * proportional token ends, so the hue being scanned matches the main lyric's hue at that time.
    * Returns null when line-wide colouring applies (line mode) or the line has no characters.
    */
   @Nullable
   private int[] monetTranslationRainbowPaletteIndices(int sourceIndex, int lineCodePointStart, int rowVisibleCount) {
      if (!this.monetRainbowEnabled || !this.monetRainbowPerChar
            || this.monetRainbowPalette == null || this.monetRainbowPalette.length == 0
            || rowVisibleCount <= 0) {
         return null;
      }
      String translation = sourceIndex >= 0 && sourceIndex < this.timedTranslations.size()
            ? this.timedTranslations.get(sourceIndex) : null;
      if (translation == null || translation.isEmpty()) {
         return null;
      }
      int totalTranslationVisible = countVisibleLyricCodePoints(translation);
      int mainVisible = 0;
      if (sourceIndex >= 0 && sourceIndex < this.timedLines.size()) {
         mainVisible = countVisibleLyricCodePoints(((TimedLine) this.timedLines.get(sourceIndex)).text);
      }
      if (mainVisible <= 0 || totalTranslationVisible <= 0) {
         return null;
      }
      int[] starts = this.monetLineStartOrdinals();
      int lineStartOrdinal = sourceIndex >= 0 && sourceIndex < starts.length ? starts[sourceIndex] : 0;
      int visibleBefore = countVisibleCodePointsBefore(translation, lineCodePointStart);
      int[] paletteIndices = new int[rowVisibleCount];
      int length = this.monetRainbowPalette.length;
      for (int i = 0; i < rowVisibleCount; i++) {
         int translationOrdinal = Math.min(totalTranslationVisible - 1, visibleBefore + i);
         int mainOrdinal = (int) ((long) translationOrdinal * (long) mainVisible / (long) totalTranslationVisible);
         if (mainOrdinal >= mainVisible) {
            mainOrdinal = mainVisible - 1;
         }
         int index = (this.monetRainbowBase + lineStartOrdinal + mainOrdinal) % length;
         if (index < 0) {
            index += length;
         }
         paletteIndices[i] = index;
      }
      return paletteIndices;
   }

   private int monetRealLineIndex(int sourceIndex) {
      int index = 0;
      int limit = Math.min(Math.max(0, sourceIndex), this.timedLines.size());
      for (int i = 0; i < limit; ++i) {
         if (!((TimedLine)this.timedLines.get(i)).prepCountdown) {
            ++index;
         }
      }
      return index;
   }

   private static boolean isVisibleLyricCodePoint(int cp) {
      return !Character.isWhitespace(cp) && !Character.isSpaceChar(cp);
   }

   private static int countVisibleLyricCodePoints(@Nullable String text) {
      if (text == null || text.isEmpty()) return 0;
      int count = 0;
      for (int i = 0; i < text.length(); ) {
         int cp = text.codePointAt(i);
         if (isVisibleLyricCodePoint(cp)) ++count;
         i += Character.charCount(cp);
      }
      return count;
   }

   private static int countVisibleCodePointsBefore(@Nullable String text, int codePointIndex) {
      if (text == null || text.isEmpty() || codePointIndex <= 0) return 0;
      int count = 0;
      int seen = 0;
      for (int i = 0; i < text.length() && seen < codePointIndex; ) {
         int cp = text.codePointAt(i);
         if (isVisibleLyricCodePoint(cp)) ++count;
         i += Character.charCount(cp);
         ++seen;
      }
      return count;
   }

   /** Visible character count before each timed line; index [size] holds the song total. */
   private int[] monetLineStartOrdinals() {
      int count = this.timedLines.size();
      int[] cached = this.monetLineOrdinalsCache;
      if (cached != null && cached.length == count + 1) {
         return cached;
      }
      int[] starts = new int[count + 1];
      int total = 0;
      for (int i = 0; i < count; ++i) {
         starts[i] = total;
         TimedLine line = (TimedLine)this.timedLines.get(i);
         if (!line.prepCountdown) {
            total += countVisibleLyricCodePoints(line.text);
         }
      }
      starts[count] = total;
      this.monetLineOrdinalsCache = starts;
      return starts;
   }

   /** Use the font sizes of the poster layout, in physical pixels, including its size setting. */
   public void setMonetTextSize(float mainPx, float subtitlePx, boolean landscape) {
      if (mainPx <= 0 || subtitlePx <= 0) return;
      monetManagedSizing = true;
      // 0.5px 以内的字号差肉眼看不出来，但它足以改变下面几个 round 结果、并让整块文字重新
      // measure/layout。以前按 0.01px 判等，画布 insets 的浮点微动每 250ms 轮询就能触发一次
      // 全量重排，看上去就是文字在整块地抖。
      // 字号容差按"肉眼看不出"的实际量给到 0.75px：这个量级在 720p 上完全不可见，
      // 但它会让整行字距重新量一遍、每个字形左右微移零点几像素。Rust 画布每 250ms 回传
      // 一次 bounds，这点微动叠起来就是"整块文字在轻轻呼吸/发颤"——正是反复反馈的那个抖。
      // 真正需要换字号（横竖屏、窗口尺寸变化、设置改动）时差异远大于 0.75px，不受影响。
      if (Math.abs(mainPx-charTextPx)<.75f && Math.abs(subtitlePx-translationCharTextPx)<.75f
            && monetLandscape == landscape) return;
      int nextRowHeight = Math.max(1, Math.round(mainPx * 1.3f));
      int nextTranslationRowHeight = Math.max(1, Math.round(subtitlePx * 1.25f));
      int nextGap = Math.round(landscape ? mainPx*.42f : dpF(42f));
      boolean geometryChanged = nextRowHeight != rowHeightPx
            || nextTranslationRowHeight != translationRowHeightPx
            || nextGap != sentenceGapPx;
      monetLandscape = landscape;
      charTextPx = mainPx;
      translationCharTextPx = subtitlePx;
      rowHeightPx = nextRowHeight;
      translationRowHeightPx = nextTranslationRowHeight;
      sentenceGapPx = nextGap;
      blurViewportExtraPx = Math.max(rowHeightPx, translationRowHeightPx) * 2f;
      wrapMeasurePaint.setTextSize(mainPx);
      // Do not rebuild at the old portrait width and then immediately rebuild at the
      // new width. Keep parsed/timed lines and resolve the final metrics in onLayout.
      if (geometryChanged) {
         monetMetricsPending = true;
         requestLayout();
      } else {
         // 行框架没变：只要按新字号重绘，不要惊动 layout。
         invalidate();
      }
   }

   public void setLyricsText(@Nullable String text) {
      String source = text == null ? "" : text;
      if (!TextUtils.equals(source, this.lyricsSourceText)) {
         this.lyricsSourceText = source;
         long token = ++this.lyricsParseToken;
         this.lyricsParseInFlight = true;
         this.lyricsParseExecutor.execute(() -> {
            ParsedLyricsData parsed = this.parseLyricsTextInternal(source);
            boolean disableBlur = this.shouldDisableBlurForContent(source, parsed);
            this.lyricsMainHandler.post(() -> {
               if (this.lyricsParseToken == token) {
                  this.lyricsParseInFlight = false;
                  this.disableBlurForCurrentContent = disableBlur;
                  this.applyParsedLyricsData(parsed);
               }
            });
         });
      }
   }

   @Nullable
   public CompactLyricSnapshot getCompactLyricSnapshot() {
      if (this.timedLines.isEmpty()) {
         for (int i = 0; i < this.plainLines.size(); i++) {
            String text = (String)this.plainLines.get(i);
            if (!TextUtils.isEmpty(text)) {
               int count = text.codePointCount(0, text.length());
               return new CompactLyricSnapshot(text, count, false);
            }
         }
         return null;
      }
      long positionMs = this.resolveRenderPositionMs();
      int low = 0;
      int high = this.timedLines.size() - 1;
      int sourceIndex = -1;
      while (low <= high) {
         int middle = (low + high) >>> 1;
         TimedLine middleLine = (TimedLine)this.timedLines.get(middle);
         if (middleLine.timeMs <= positionMs) {
            sourceIndex = middle;
            low = middle + 1;
         } else {
            high = middle - 1;
         }
      }
      while (sourceIndex >= 0
            && ((TimedLine)this.timedLines.get(sourceIndex)).prepCountdown) {
         --sourceIndex;
      }
      if (sourceIndex < 0) {
         for (int i = 0; i < this.timedLines.size(); i++) {
            TimedLine line = (TimedLine)this.timedLines.get(i);
            if (!line.prepCountdown) {
               sourceIndex = i;
               break;
            }
         }
      }
      if (sourceIndex < 0 || sourceIndex >= this.timedLines.size()) {
         return null;
      }
      TimedLine line = (TimedLine)this.timedLines.get(sourceIndex);
      if (line.prepCountdown || TextUtils.isEmpty(line.text)) {
         return null;
      }
      KaraokeTimeline timeline = line.karaokeTimeline;
      int lineCodePointCount = line.text.codePointCount(0, line.text.length());
      if (timeline == null) {
         return new CompactLyricSnapshot(line.text, lineCodePointCount, false);
      }
      return new CompactLyricSnapshot(
            line.text,
            this.resolveCompactKaraokeRevealCodePoints(timeline, positionMs, lineCodePointCount),
            true
      );
   }

   public void setCompactSnapshotOnly(boolean enabled) {
      if (this.compactSnapshotOnly == enabled) return;
      if (!this.rowHolders.isEmpty() || !this.sourceGroups.isEmpty()) {
         throw new IllegalStateException("Compact snapshot mode must be selected before lyrics are parsed");
      }
      this.compactSnapshotOnly = enabled;
   }

   @NonNull
   public List<String> getCompactLyricTexts() {
      ArrayList<String> result = new ArrayList<>();
      if (!this.timedLines.isEmpty()) {
         for (int i = 0; i < this.timedLines.size(); i++) {
            TimedLine line = (TimedLine)this.timedLines.get(i);
            if (!line.prepCountdown && !TextUtils.isEmpty(line.text)) result.add(line.text);
         }
      } else {
         for (int i = 0; i < this.plainLines.size(); i++) {
            String line = (String)this.plainLines.get(i);
            if (!TextUtils.isEmpty(line)) result.add(line);
         }
      }
      return Collections.unmodifiableList(result);
   }

   private float resolveCompactKaraokeRevealCodePoints(@NonNull KaraokeTimeline timeline,
                                                        long positionMs,
                                                        int lineCodePointCount) {
      int tokenCount = Math.min(
            Math.min(timeline.tokenTimeMs.length, timeline.tokenStartCodePoint.length),
            Math.min(timeline.tokenEndCodePoint.length, timeline.tokenVisibleCodePointCount.length)
      );
      if (tokenCount <= 0 || positionMs < timeline.tokenTimeMs[0]) {
         return 0.0F;
      }
      int tokenIndex = 0;
      for (int i = 1; i < tokenCount; i++) {
         if (positionMs < timeline.tokenTimeMs[i]) break;
         tokenIndex = i;
      }
      int start = Math.max(0, Math.min(lineCodePointCount, timeline.tokenStartCodePoint[tokenIndex]));
      int end = Math.max(start, Math.min(lineCodePointCount, timeline.tokenEndCodePoint[tokenIndex]));
      int visibleCount = Math.max(0, timeline.tokenVisibleCodePointCount[tokenIndex]);
      if (visibleCount <= 0) {
         return end;
      }
      long durationMs = Math.max(1L, this.resolveKaraokeTokenDurationMs(timeline, tokenIndex, tokenCount));
      float local = Math.max(0.0F, Math.min(1.0F,
            (float)(positionMs - timeline.tokenTimeMs[tokenIndex]) / durationMs));
      float visibleProgress = local * visibleCount;
      if (visibleProgress >= visibleCount) return end;
      int targetOrdinal = Math.max(0, Math.min(visibleCount - 1, (int)Math.floor(visibleProgress)));
      float targetLocal = Math.max(0.0F, Math.min(1.0F, visibleProgress - targetOrdinal));
      for (int codePoint = start; codePoint < end; codePoint++) {
         if (timeline.resolveVisibleOrdinalInToken(codePoint) == targetOrdinal) {
            return Math.min(lineCodePointCount, codePoint + targetLocal);
         }
      }
      return start;
   }

   public void cancelPendingLyricsWork() {
      if (this.lyricsParseInFlight) {
         ++this.lyricsParseToken;
         this.lyricsParseInFlight = false;
         this.lyricsSourceText = "";
      }
      if (this.rowBuildActive) {
         ++this.rowBuildGeneration;
         this.rowBuildActive = false;
         this.rowBuildOnPrepared = null;
         this.wrappedMainRows = null;
         this.wrappedTranslationRows = null;
         android.view.Choreographer.getInstance().removeFrameCallback(this.rowBuildFrame);
         this.recycleRowHoldersToPool();
         this.rowHolders.clear();
         this.sourceGroups.clear();
         this.prepSourceGroups.clear();
      }
   }

   public void prewarmLyricsText(@Nullable String text) {
      String source = text == null ? "" : text;
      if (!TextUtils.isEmpty(source) && !TextUtils.equals(source, this.lyricsSourceText)) {
         long token = ++this.lyricsParseToken;
         this.lyricsParseInFlight = true;
         this.lyricsSourceText = source;
         this.lyricsParseExecutor.execute(() -> {
            ParsedLyricsData parsed = this.parseLyricsTextInternal(source);
            boolean disableBlur = this.shouldDisableBlurForContent(source, parsed);
            this.lyricsMainHandler.post(() -> {
               if (this.lyricsParseToken == token) {
                  this.lyricsParseInFlight = false;
                  this.disableBlurForCurrentContent = disableBlur;
                  this.applyParsedLyricsData(parsed);
               }
            });
         });
      }
   }

   /** The current lyrics' timed lines, for the 3D lyric stage. */
   @NonNull
   public List<LyricStageLine> getStageLines() {
      ArrayList<LyricStageLine> out = new ArrayList<>();
      ParsedLyricsData parsed = this.parsedForStage;
      if (parsed == null) return out;
      for (int i = 0; i < parsed.timedLines.size(); ++i) {
         TimedLine line = (TimedLine)parsed.timedLines.get(i);
         if (line.prepCountdown || TextUtils.isEmpty(line.text)) continue;
         KaraokeTimeline timeline = line.karaokeTimeline;
         out.add(new LyricStageLine(
               line.timeMs,
               line.text,
               timeline == null ? null : timeline.tokenTimeMs,
               timeline == null ? null : timeline.tokenStartCodePoint,
               timeline == null ? null : timeline.tokenEndCodePoint,
               timeline == null ? -1L : timeline.terminalEndMs));
      }
      return out;
   }

   /** The translation of each of {@link #getStageLines()}'s lines, in the same order (null for none). */
   public List<String> getStageTranslations() {
      ArrayList<String> out = new ArrayList<>();
      ParsedLyricsData parsed = this.parsedForStage;
      if (parsed == null) return out;
      for (int i = 0; i < parsed.timedLines.size(); ++i) {
         TimedLine line = (TimedLine)parsed.timedLines.get(i);
         if (line.prepCountdown || TextUtils.isEmpty(line.text)) continue;
         out.add(i < parsed.timedTranslations.size() ? (String)parsed.timedTranslations.get(i) : null);
      }
      return out;
   }

   /** Told on the main thread each time new lyrics have been parsed. */
   public void setStageLinesListener(@Nullable Runnable listener) {
      this.stageLinesListener = listener;
   }

   @Nullable
   private ParsedLyricsData parsedForStage;
   @Nullable
   private Runnable stageLinesListener;

   private void applyParsedLyricsData(@NonNull ParsedLyricsData parsed) {
      this.parsedForStage = parsed;
      if (this.stageLinesListener != null) this.stageLinesListener.run();
      this.timedLines.clear();
      this.focusSpecs = new FocusSpec[0];
      this.focusResolved = new boolean[0];
      this.clearFocusOverlay();
      this.monetLineOrdinalsCache = null;
      this.timedNonLyricLines.clear();
      this.timedTranslations.clear();
      this.timedTranslationTimelines.clear();
      this.plainLines.clear();
      this.plainTranslations.clear();
      this.hideNonLyricHintView();
      this.manualScrollAllowedForCurrentContent = this.shouldAllowManualScrollForParsedContent(this.lyricsSourceText, parsed);
      if (!parsed.timedLines.isEmpty()) {
         long previousStampMs = 0L;

         for(int i = 0; i < parsed.timedLines.size(); ++i) {
            TimedLine line = (TimedLine)parsed.timedLines.get(i);
            String translation = i < parsed.timedTranslations.size() ? (String)parsed.timedTranslations.get(i) : null;
            long gapMs = line.timeMs - previousStampMs;
            long threshold = previousStampMs <= 0L ? 10000L : 25000L;
            if (gapMs >= threshold) {
               long prepStartMs;
               if (previousStampMs <= 0L) {
                  prepStartMs = 0L;
               } else {
                  long dynamicLeadMs = Math.max(4000L, gapMs / 2L);
                  dynamicLeadMs = Math.min(dynamicLeadMs, 12000L);
                  prepStartMs = Math.max(previousStampMs + 1L, line.timeMs - dynamicLeadMs);
               }

               this.timedLines.add(new TimedLine(prepStartMs, "●●●", true, line.timeMs));
               this.timedTranslations.add((String)null);
               this.timedTranslationTimelines.add((KaraokeTimeline)null);
            }

            this.timedLines.add(new TimedLine(line.timeMs, line.text, false, -1L, line.karaokeTimeline));
            this.timedTranslations.add(translation);
            this.timedTranslationTimelines.add(i < parsed.timedTranslationTimelines.size() ? (KaraokeTimeline)parsed.timedTranslationTimelines.get(i) : null);
            previousStampMs = line.timeMs;
         }

         // A held last note ends before whatever is shown next (the next line or its countdown).
         for(int i = 0; i + 1 < this.timedLines.size(); ++i) {
            long nextStartMs = ((TimedLine)this.timedLines.get(i + 1)).timeMs;
            this.clampTerminalEnd(((TimedLine)this.timedLines.get(i)).karaokeTimeline, nextStartMs);
            this.clampTerminalEnd((KaraokeTimeline)this.timedTranslationTimelines.get(i), nextStartMs);
         }
      }

      this.karaokeFinalizedMotionEndMs = new long[this.timedLines.size()];
      java.util.Arrays.fill(this.karaokeFinalizedMotionEndMs, Long.MIN_VALUE);

      this.timedNonLyricLines.addAll(parsed.timedNonLyricLines);
      this.plainLines.addAll(parsed.plainLines);
      this.plainTranslations.addAll(parsed.plainTranslations);
      this.hasTranslationContent = this.containsNonEmptyTranslation(parsed.timedTranslations) || this.containsNonEmptyTranslation(parsed.plainTranslations);
      this.updateIntroPrepEligibility();
      if (this.compactSnapshotOnly) {
         this.activeSourceIndex = -1;
         this.visualSourceIndex = -1;
         this.dispatchTranslationStateChangedIfNeeded();
         this.dispatchRowsReady();
         return;
      }
      this.rebuildRows();
      this.activeSourceIndex = -1;
      this.visualSourceIndex = -1;
      if (this.rowBuildActive) {
         this.dispatchTranslationStateChangedIfNeeded();
         return;
      }
      this.resolveAndApplyActiveSource(true);
      this.scheduleTimedLyricsFrameLoopIfNeeded();
      this.dispatchTranslationStateChangedIfNeeded();
      this.dispatchRowsReady();
      this.requestLayout();
      this.postInvalidateOnAnimation();
   }

   private void dispatchRowsReady() {
      if (this.rowsReadyListener != null) {
         this.rowsReadyListener.onRowsReady();
      }

   }

   private boolean containsNonEmptyTranslation(@NonNull List<String> translations) {
      for(int i = 0; i < translations.size(); ++i) {
         if (!TextUtils.isEmpty((CharSequence)translations.get(i))) {
            return true;
         }
      }

      return false;
   }

   private void updateIntroPrepEligibility() {
      boolean eligible = false;

      for(int i = 0; i < this.timedLines.size(); ++i) {
         if (((TimedLine)this.timedLines.get(i)).prepCountdown) {
            eligible = true;
            break;
         }
      }

      if (this.introPrepEligible != eligible) {
         this.introPrepEligible = eligible;
         if (this.introPrepEligible && this.tickerEnabled) {
            this.refreshPrepCountdownRows(this.resolveRenderPositionMs());
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }

         this.invalidate();
      }
   }

   @NonNull
   private ParsedLyricsData parseLyricsTextInternal(@Nullable String text) {
      ArrayList<TimedLine> parsedTimedLines = new ArrayList<>();
      ArrayList<TimedLine> parsedTimedNonLyricLines = new ArrayList<>();
      ArrayList<String> parsedTimedTranslations = new ArrayList<>();
      ArrayList<KaraokeTimeline> parsedTimedTranslationTimelines = new ArrayList<>();
      ArrayList<String> parsedPlainLines = new ArrayList<>();
      ArrayList<String> parsedPlainTranslations = new ArrayList<>();
      if (TextUtils.isEmpty(text)) {
         return new ParsedLyricsData(parsedTimedLines, parsedTimedNonLyricLines, parsedTimedTranslations, parsedTimedTranslationTimelines, parsedPlainLines, parsedPlainTranslations);
      } else {
         String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
         String[] rawLines = normalized.split("\n");
         ArrayList<TimedTextToken> timedTokens = new ArrayList<>();
         int emittedOrder = 0;
         String pendingUntimedPerformerMarker = null;

         for(String rawLine : rawLines) {
            if (!TextUtils.isEmpty(rawLine)) {
               boolean containsTimedTag = LRC_TIME_PATTERN.matcher(rawLine).find();
               ArrayList<TimedTextToken> lineTokens = this.parseTimedTokensForRawLine(rawLine, emittedOrder);
               if (!lineTokens.isEmpty()) {
                  TimedTextToken firstLyricToken = null;
                  boolean hasExplicitTimedPerformerMarker = false;
                  for(TimedTextToken token : lineTokens) {
                     if (!TextUtils.isEmpty(token.performerMarker)) {
                        hasExplicitTimedPerformerMarker = true;
                     } else if (!token.nonLyric && firstLyricToken == null) {
                        firstLyricToken = token;
                     }
                  }

                  if (hasExplicitTimedPerformerMarker) {
                     // An explicitly timed declaration is authoritative and replaces any
                     // un-timed declaration waiting to be attached to a following lyric.
                     pendingUntimedPerformerMarker = null;
                  } else if (!TextUtils.isEmpty(pendingUntimedPerformerMarker)
                        && firstLyricToken != null) {
                     timedTokens.add(new TimedTextToken(
                           firstLyricToken.timeMs,
                           emittedOrder++,
                           pendingUntimedPerformerMarker,
                           false,
                           (KaraokeTimeline)null,
                           pendingUntimedPerformerMarker
                     ));
                     pendingUntimedPerformerMarker = null;
                  }
                  timedTokens.addAll(lineTokens);
                  emittedOrder += lineTokens.size();
               } else if (!containsTimedTag) {
                  String plainText = this.normalizeLyricLineText(LyricRowWrapper.collapseSpaces(rawLine));
                  String performerMarker = this.extractPerformerMarkerLabel(plainText);
                  if (performerMarker != null) {
                     // Some providers omit a timestamp on a performer-only row. In timed
                     // lyrics, treat it as state for the next actual lyric instead of
                     // rendering the declaration as a scrolling row.
                     pendingUntimedPerformerMarker = performerMarker;
                  } else if (!this.shouldSkipLyricLineText(plainText)
                        && !this.isLikelyNonLyricLine(plainText)) {
                     parsedPlainLines.add(plainText);
                     parsedPlainTranslations.add((String)null);
                  }
               }
            }
         }

         if (timedTokens.isEmpty()) {
            return new ParsedLyricsData(parsedTimedLines, parsedTimedNonLyricLines, parsedTimedTranslations, parsedTimedTranslationTimelines, parsedPlainLines, parsedPlainTranslations);
         } else {
            timedTokens.sort((a, b) -> a.timeMs != b.timeMs ? Long.compare(a.timeMs, b.timeMs) : Integer.compare(a.order, b.order));
            ArrayList<TimedTextToken> lyricTokens = new ArrayList<>(timedTokens.size());

            int j;
            for(int i = 0; i < timedTokens.size(); i = j) {
               long time = ((TimedTextToken)timedTokens.get(i)).timeMs;
               ArrayList<String> nonLyricChunk = new ArrayList<>();

               for(j = i; j < timedTokens.size() && ((TimedTextToken)timedTokens.get(j)).timeMs == time; ++j) {
                  TimedTextToken token = (TimedTextToken)timedTokens.get(j);
                  if (!TextUtils.isEmpty(token.performerMarker)) {
                     // A singer declaration ("周杰伦：") is not a line of the lyrics.
                     continue;
                  } else if (token.nonLyric) {
                     String hint = this.normalizeNonLyricHintText(token.text);
                     if (!TextUtils.isEmpty(hint)) {
                        nonLyricChunk.add(hint);
                     }
                  } else {
                     lyricTokens.add(token);
                  }
               }

               if (!nonLyricChunk.isEmpty()) {
                  StringBuilder builder = new StringBuilder((String)nonLyricChunk.get(0));

                  for(int k = 1; k < nonLyricChunk.size(); ++k) {
                     if (builder.length() > 0) {
                        builder.append(" · ");
                     }

                     builder.append((String)nonLyricChunk.get(k));
                  }

                  String hintLine = builder.toString().trim();
                  if (!TextUtils.isEmpty(hintLine)) {
                     parsedTimedNonLyricLines.add(new TimedLine(time, "· " + hintLine));
                  }
               }
            }

            java.util.IdentityHashMap<TimedTextToken, TimedTextToken> attachedTranslations = this.attachMixedFormatTranslations(lyricTokens);
            int cursor = 0;

            while(cursor < lyricTokens.size()) {
               TimedTextToken primaryToken = (TimedTextToken)lyricTokens.get(cursor);
               ++cursor;
               String translation = null;
               KaraokeTimeline translationTimeline = null;

               int translationSegments = 0;
               TimedTextToken attachedTranslation = attachedTranslations.get(primaryToken);
               if (attachedTranslation != null) {
                  translation = attachedTranslation.text;
                  translationSegments = 1;
               }
               for(; attachedTranslation == null && cursor < lyricTokens.size() && this.isTranslationPairCandidate(primaryToken, (TimedTextToken)lyricTokens.get(cursor)); ++translationSegments) {
                  TimedTextToken candidate = (TimedTextToken)lyricTokens.get(cursor);
                  ++cursor;
                  if (translation == null) {
                     translation = candidate.text;
                     translationTimeline = candidate.karaokeTimeline;
                  } else if (!TextUtils.isEmpty(candidate.text)) {
                     translation = translation + " / " + candidate.text;
                  }
               }

               if (TextUtils.isEmpty(translation)) {
                  translation = null;
                  translationTimeline = null;
               } else {
                  if (translationSegments > 1) {
                     translationTimeline = null;
                  }

                  if (translationTimeline == null && primaryToken.karaokeTimeline != null) {
                     translationTimeline = this.buildMappedTranslationKaraokeTimeline(primaryToken.karaokeTimeline, translation);
                  }
               }

               parsedTimedLines.add(new TimedLine(primaryToken.timeMs, primaryToken.text, false, -1L, primaryToken.karaokeTimeline));
               parsedTimedTranslations.add(translation);
               parsedTimedTranslationTimelines.add(translationTimeline);
            }

            return new ParsedLyricsData(parsedTimedLines, parsedTimedNonLyricLines, parsedTimedTranslations, parsedTimedTranslationTimelines, parsedPlainLines, parsedPlainTranslations);
         }
      }
   }

   /**
    * Mixed-format lyrics: word-by-word lines, each followed in the file by a line-timed translation
    * whose timestamp comes from another clock (NetEase yrc lines start at 01.68 while their
    * translation says 02.02), so the two seldom share a time. A line-timed line straight after a
    * word-by-word one, starting from a moment before it up to its last word, is its translation.
    * The translations found are taken out of {@code lyricTokens}; the map gives each one's line.
    */
   @NonNull
   private java.util.IdentityHashMap<TimedTextToken, TimedTextToken> attachMixedFormatTranslations(@NonNull ArrayList<TimedTextToken> lyricTokens) {
      java.util.IdentityHashMap<TimedTextToken, TimedTextToken> attached = new java.util.IdentityHashMap<>();
      android.util.SparseArray<TimedTextToken> byOrder = new android.util.SparseArray<>(lyricTokens.size());
      for (TimedTextToken token : lyricTokens) {
         byOrder.put(token.order, token);
      }
      java.util.IdentityHashMap<TimedTextToken, Boolean> taken = new java.util.IdentityHashMap<>();
      for (TimedTextToken primary : lyricTokens) {
         KaraokeTimeline timeline = primary.karaokeTimeline;
         if (timeline == null || timeline.tokenTimeMs.length < 2 || taken.containsKey(primary)) continue;
         TimedTextToken next = byOrder.get(primary.order + 1);
         if (next == null || next.karaokeTimeline != null || taken.containsKey(next) || attached.containsKey(next)) continue;
         long lastWordMs = timeline.tokenTimeMs[timeline.tokenTimeMs.length - 1];
         if (next.timeMs < primary.timeMs - MIXED_TRANSLATION_LEAD_MS || next.timeMs >= lastWordMs) continue;
         if (TextUtils.isEmpty(next.text) || TextUtils.equals(primary.text, next.text)) continue;
         attached.put(primary, next);
         taken.put(next, Boolean.TRUE);
      }
      if (!taken.isEmpty()) {
         lyricTokens.removeIf(taken::containsKey);
      }
      return attached;
   }

   private boolean isTranslationPairCandidate(@NonNull TimedTextToken primary, @NonNull TimedTextToken candidate) {
      if (candidate.nonLyric || !TextUtils.isEmpty(candidate.performerMarker)) {
         return false;
      } else {
         long dt = candidate.timeMs - primary.timeMs;
         if (dt >= 0L && dt <= 140L) {
            if (candidate.order <= primary.order) {
               return false;
            } else {
               return !TextUtils.equals(primary.text, candidate.text);
            }
         } else {
            return false;
         }
      }
   }

   @NonNull
   private ArrayList<TimedTextToken> parseTimedTokensForRawLine(@NonNull String rawLine, int baseOrder) {
      ArrayList<TimedTextToken> out = new ArrayList<>();
      Matcher matcher = LRC_TIME_PATTERN.matcher(rawLine);
      ArrayList<Long> stamps = new ArrayList<>();
      ArrayList<Integer> stampStarts = new ArrayList<>();
      ArrayList<Integer> stampEnds = new ArrayList<>();

      while(matcher.find()) {
         long stamp = this.parseTimestampMs(matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4));
         if (stamp >= 0L) {
            stamps.add(stamp);
            stampStarts.add(matcher.start());
            stampEnds.add(matcher.end());
         }
      }

      if (stamps.isEmpty()) {
         return out;
      } else {
         String plainAfterTags = this.normalizeLyricLineText(LyricRowWrapper.collapseSpaces(LRC_TIME_PATTERN.matcher(rawLine).replaceAll("")));
         ArrayList<String> segments = new ArrayList<>(stamps.size());
         int nonEmptySegmentCount = 0;
         int singleSegmentIndex = -1;
         String singleSegmentText = null;

         for(int i = 0; i < stamps.size(); ++i) {
            int segStart = (Integer)stampEnds.get(i);
            int segEnd = i + 1 < stamps.size() ? (Integer)stampStarts.get(i + 1) : rawLine.length();
            if (segEnd < segStart) {
               segEnd = segStart;
            }

            String segment = this.normalizeTimedSegment(rawLine.substring(segStart, segEnd));
            segments.add(segment);
            if (this.hasVisibleTimedSegmentContent(segment)) {
               ++nonEmptySegmentCount;
               singleSegmentText = segment;
               singleSegmentIndex = i;
            }
         }

         if (stamps.size() > 1 && nonEmptySegmentCount >= 2) {
            StringBuilder textBuilder = new StringBuilder();
            ArrayList<Long> tokenTimeMs = new ArrayList<>();
            ArrayList<Integer> tokenEndCodePoint = new ArrayList<>();
            int codePointCursor = 0;

            for(int i = 0; i < segments.size(); ++i) {
               String segment = (String)segments.get(i);
               if (this.hasVisibleTimedSegmentContent(segment)) {
                  textBuilder.append(segment);
                  int cpCount = segment.codePointCount(0, segment.length());
                  if (cpCount > 0) {
                     codePointCursor += cpCount;
                     tokenTimeMs.add((Long)stamps.get(i));
                     tokenEndCodePoint.add(codePointCursor);
                  }
               }
            }

            // An empty timestamp after the last word is where that word ends (a held last note):
            // start times alone would give it only the length of the word before it.
            long terminalEndMs = -1L;
            if (!tokenTimeMs.isEmpty()) {
               long lastTokenMs = (Long)tokenTimeMs.get(tokenTimeMs.size() - 1);
               int lastVisible = -1;
               for(int i = 0; i < segments.size(); ++i) {
                  if (this.hasVisibleTimedSegmentContent((String)segments.get(i))) lastVisible = i;
               }
               if (lastVisible >= 0 && lastVisible + 1 < stamps.size() && (Long)stamps.get(lastVisible + 1) > lastTokenMs) {
                  terminalEndMs = (Long)stamps.get(lastVisible + 1);
               }
            }

            String rawLineText = textBuilder.length() > 0 ? textBuilder.toString() : plainAfterTags;
            int leadingTrimmedCodePoints = this.countLeadingLineEdgeWhitespaceCodePoints(rawLineText);
            String lineText = this.normalizeLyricLineText(rawLineText);
            if (this.shouldSkipLyricLineText(lineText)) {
               return out;
            } else {
               String performerMarker = this.extractPerformerMarkerLabel(lineText);
               boolean nonLyric = performerMarker == null && this.isLikelyNonLyricLine(lineText);
               KaraokeTimeline timeline = nonLyric || performerMarker != null
                     ? null
                     : this.buildKaraokeTimeline(tokenTimeMs, this.adjustTokenEndCodePointsForTrim(tokenEndCodePoint, leadingTrimmedCodePoints, lineText), lineText);
               if (timeline != null && terminalEndMs > 0L) timeline.terminalEndMs = terminalEndMs;
               long startTime = !tokenTimeMs.isEmpty() ? (Long)tokenTimeMs.get(0) : (Long)stamps.get(0);
               out.add(new TimedTextToken(startTime, baseOrder, lineText, nonLyric, timeline, performerMarker));
               return out;
            }
         } else {
            String lineText = this.normalizeLyricLineText(TextUtils.isEmpty(singleSegmentText) ? plainAfterTags : singleSegmentText);
            if (this.shouldSkipLyricLineText(lineText)) {
               return out;
            } else {
               String performerMarker = this.extractPerformerMarkerLabel(lineText);
               boolean nonLyric = performerMarker == null && this.isLikelyNonLyricLine(lineText);
               if (nonEmptySegmentCount == 1 && singleSegmentIndex >= 0 && singleSegmentIndex < stamps.size() - 1) {
                  long anchorTime = (Long)stamps.get(singleSegmentIndex);
                  out.add(new TimedTextToken(anchorTime, baseOrder, lineText, nonLyric, (KaraokeTimeline)null, performerMarker));
                  return out;
               } else {
                  for(int i = 0; i < stamps.size(); ++i) {
                     out.add(new TimedTextToken((Long)stamps.get(i), baseOrder + i, lineText, nonLyric, (KaraokeTimeline)null, performerMarker));
                  }

                  return out;
               }
            }
         }
      }
   }

   @Nullable
   private KaraokeTimeline buildKaraokeTimeline(@NonNull List<Long> tokenTimeMs, @NonNull List<Integer> tokenEndCodePoint, @NonNull String lineText) {
      return this.buildKaraokeTimeline(tokenTimeMs, tokenEndCodePoint, null, lineText);
   }

   @Nullable
   private KaraokeTimeline buildKaraokeTimeline(@NonNull List<Long> tokenTimeMs,
                                                @NonNull List<Integer> tokenEndCodePoint,
                                                @Nullable List<Long> tokenEndTimeMs,
                                                @NonNull String lineText) {
      int size = Math.min(tokenTimeMs.size(), tokenEndCodePoint.size());
      if (size <= 1) {
         return null;
      } else {
         int[] lineCodePoints = lineText.codePoints().toArray();
         int lineCodePointCount = lineCodePoints.length;
         long[] timeMs = new long[size];
         long[] endTimeMs = new long[size];
         int[] endCp = new int[size];
         int cursor = 0;
         long lastTime = Long.MIN_VALUE;
         int lastEndCp = 0;
         boolean hasEndTimes = tokenEndTimeMs != null && tokenEndTimeMs.size() == tokenTimeMs.size();

         for(int i = 0; i < size; ++i) {
            long stamp = (Long)tokenTimeMs.get(i);
            int end = Math.max(0, Math.min(lineCodePointCount, (Integer)tokenEndCodePoint.get(i)));
            if (end > lastEndCp) {
               if (cursor > 0 && stamp < lastTime) {
                  stamp = lastTime;
               }
               long explicitEnd = hasEndTimes && tokenEndTimeMs.get(i) != null
                     ? tokenEndTimeMs.get(i) : Long.MIN_VALUE;
               if (cursor > 0 && stamp == timeMs[cursor - 1]) {
                  // Chords/echo words sharing one start stamp form one scan cell: extend its
                  // coverage and keep the latest sung end instead of a 1 ms token.
                  endCp[cursor - 1] = end;
                  if (explicitEnd > endTimeMs[cursor - 1]) {
                     endTimeMs[cursor - 1] = explicitEnd;
                  }
                  lastEndCp = end;
                  continue;
               }

               timeMs[cursor] = stamp;
               endTimeMs[cursor] = explicitEnd;
               endCp[cursor] = end;
               lastTime = stamp;
               lastEndCp = end;
               ++cursor;
            }
         }

         if (cursor <= 1) {
            return null;
         } else {
            long[] compactTimeMs = timeMs;
            long[] compactEndTimesMs = endTimeMs;
            int[] compactEndCp = endCp;
            if (cursor != size) {
               compactTimeMs = new long[cursor];
               compactEndTimesMs = new long[cursor];
               compactEndCp = new int[cursor];
               System.arraycopy(timeMs, 0, compactTimeMs, 0, cursor);
               System.arraycopy(endTimeMs, 0, compactEndTimesMs, 0, cursor);
               System.arraycopy(endCp, 0, compactEndCp, 0, cursor);
            }

            return this.buildKaraokeTimelineWithTextShape(compactTimeMs, compactEndCp, compactEndTimesMs, lineCodePoints);
         }
      }
   }

   @NonNull
   private KaraokeTimeline buildKaraokeTimelineWithTextShape(@NonNull long[] tokenTimeMs, @NonNull int[] tokenEndCodePoint, @NonNull int[] lineCodePoints) {
      return this.buildKaraokeTimelineWithTextShape(tokenTimeMs, tokenEndCodePoint, null, lineCodePoints);
   }

   @NonNull
   private KaraokeTimeline buildKaraokeTimelineWithTextShape(@NonNull long[] tokenTimeMs,
                                                             @NonNull int[] tokenEndCodePoint,
                                                             @Nullable long[] tokenEndTimeMs,
                                                             @NonNull int[] lineCodePoints) {
      int tokenCount = Math.min(tokenTimeMs.length, tokenEndCodePoint.length);
      int[] tokenStartCodePoint = new int[tokenCount];
      int[] tokenVisibleCodePointCount = new int[tokenCount];
      int[] codePointVisibleOrdinalInToken = new int[lineCodePoints.length];

      for(int i = 0; i < codePointVisibleOrdinalInToken.length; ++i) {
         codePointVisibleOrdinalInToken[i] = -1;
      }

      int previousEnd = 0;

      for(int tokenIndex = 0; tokenIndex < tokenCount; ++tokenIndex) {
         int start = Math.max(0, Math.min(lineCodePoints.length, previousEnd));
         int end = Math.max(start, Math.min(lineCodePoints.length, tokenEndCodePoint[tokenIndex]));
         tokenStartCodePoint[tokenIndex] = start;
         int visibleOrdinal = 0;

         for(int codePointIndex = start; codePointIndex < end; ++codePointIndex) {
            if (!Character.isWhitespace(lineCodePoints[codePointIndex])) {
               codePointVisibleOrdinalInToken[codePointIndex] = visibleOrdinal++;
            }
         }

         tokenVisibleCodePointCount[tokenIndex] = visibleOrdinal;
         previousEnd = end;
      }

      long[] safeEndTimesMs = tokenEndTimeMs != null && tokenEndTimeMs.length == tokenCount ? tokenEndTimeMs : null;
      long averageGlyphIntervalMs = this.resolveAverageKaraokeGlyphIntervalMs(
            tokenTimeMs,
            safeEndTimesMs,
            tokenStartCodePoint,
            tokenEndCodePoint,
            tokenVisibleCodePointCount,
            codePointVisibleOrdinalInToken,
            lineCodePoints
      );
      return new KaraokeTimeline(tokenTimeMs, safeEndTimesMs, tokenStartCodePoint, tokenEndCodePoint, tokenVisibleCodePointCount, codePointVisibleOrdinalInToken, averageGlyphIntervalMs);
   }

   private long resolveAverageKaraokeGlyphIntervalMs(
         @NonNull long[] tokenTimeMs,
         @Nullable long[] tokenEndTimeMs,
         @NonNull int[] tokenStartCodePoint,
         @NonNull int[] tokenEndCodePoint,
         @NonNull int[] tokenVisibleCodePointCount,
         @NonNull int[] codePointVisibleOrdinalInToken,
         @NonNull int[] lineCodePoints
   ) {
      int tokenCount = Math.min(
            Math.min(tokenTimeMs.length, tokenStartCodePoint.length),
            Math.min(tokenEndCodePoint.length, tokenVisibleCodePointCount.length)
      );
      if (tokenCount <= 0 || lineCodePoints.length <= 1) {
         return KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
      }

      double intervalSumMs = 0.0;
      int intervalCount = 0;
      double previousUnitStartMs = Double.NaN;
      int local = 0;
      while(local < lineCodePoints.length) {
         int unitEnd = this.resolveKaraokeLanguageUnitEnd(lineCodePoints, local);
         double unitStartMs = Double.POSITIVE_INFINITY;
         for(int codePointIndex = local; codePointIndex < unitEnd; ++codePointIndex) {
            double codePointStartMs = this.resolveKaraokeCodePointStartTimeMs(
                  codePointIndex,
                  tokenTimeMs,
                  tokenEndTimeMs,
                  tokenStartCodePoint,
                  tokenEndCodePoint,
                  tokenVisibleCodePointCount,
                  codePointVisibleOrdinalInToken,
                  tokenCount
            );
            unitStartMs = Math.min(unitStartMs, codePointStartMs);
         }

         if (unitStartMs != Double.POSITIVE_INFINITY) {
            if (!Double.isNaN(previousUnitStartMs)) {
               double intervalMs = unitStartMs - previousUnitStartMs;
               if (intervalMs > 0.0 && intervalMs <= (double)KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS) {
                  intervalSumMs += intervalMs;
                  ++intervalCount;
               }
            }

            previousUnitStartMs = unitStartMs;
         }

         local = Math.max(local + 1, unitEnd);
      }

      return intervalCount > 0
            ? Math.max(1L, Math.round(intervalSumMs / (double)intervalCount))
            : KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
   }

   private double resolveKaraokeCodePointStartTimeMs(
         int codePointIndex,
         @NonNull long[] tokenTimeMs,
         @Nullable long[] tokenEndTimeMs,
         @NonNull int[] tokenStartCodePoint,
         @NonNull int[] tokenEndCodePoint,
         @NonNull int[] tokenVisibleCodePointCount,
         @NonNull int[] codePointVisibleOrdinalInToken,
         int tokenCount
   ) {
      if (codePointIndex < 0 || codePointIndex >= codePointVisibleOrdinalInToken.length) {
         return Double.POSITIVE_INFINITY;
      }

      for(int tokenIndex = 0; tokenIndex < tokenCount; ++tokenIndex) {
         if (codePointIndex < tokenStartCodePoint[tokenIndex]) {
            break;
         }

         if (codePointIndex >= tokenEndCodePoint[tokenIndex]) {
            continue;
         }

         int visibleOrdinal = codePointVisibleOrdinalInToken[codePointIndex];
         int visibleCount = Math.max(0, tokenVisibleCodePointCount[tokenIndex]);
         if (visibleOrdinal < 0 || visibleCount <= 0) {
            return Double.POSITIVE_INFINITY;
         }

         long tokenDurationMs = this.resolveKaraokeTokenDurationMs(tokenTimeMs, tokenEndTimeMs, tokenIndex, tokenCount);
         double codePointDurationMs = (double)Math.max(1L, tokenDurationMs) / (double)visibleCount;
         return (double)tokenTimeMs[tokenIndex] + codePointDurationMs * (double)visibleOrdinal;
      }

      return Double.POSITIVE_INFINITY;
   }

   private long resolveKaraokeTokenDurationMs(@NonNull long[] tokenTimeMs, @Nullable long[] tokenEndTimeMs, int tokenIndex, int tokenCount) {
      long tokenStartMs = tokenTimeMs[tokenIndex];
      if (tokenEndTimeMs != null && tokenIndex < tokenEndTimeMs.length) {
         long explicitEndMs = tokenEndTimeMs[tokenIndex];
         if (explicitEndMs > tokenStartMs) {
            long durationMs = explicitEndMs - tokenStartMs;
            if (tokenIndex + 1 < tokenCount && tokenTimeMs[tokenIndex + 1] > tokenStartMs) {
               // A held word may overlap the next token slightly in imperfect tags; never let
               // the sweep run backwards when the next word begins.
               durationMs = Math.min(durationMs, tokenTimeMs[tokenIndex + 1] - tokenStartMs);
            }
            return Math.max(1L, durationMs);
         }
      }

      if (tokenIndex + 1 < tokenCount && tokenTimeMs[tokenIndex + 1] > tokenStartMs) {
         return tokenTimeMs[tokenIndex + 1] - tokenStartMs;
      }

      if (tokenIndex > 0 && tokenStartMs > tokenTimeMs[tokenIndex - 1]) {
         return tokenStartMs - tokenTimeMs[tokenIndex - 1];
      }

      return KARAOKE_TERMINAL_SCAN_MS;
   }

   private int resolveKaraokeLanguageUnitEnd(@NonNull int[] codePoints, int startIndex) {
      int count = codePoints.length;
      int local = Math.max(0, Math.min(count, startIndex));
      if (local >= count) {
         return count;
      }

      int cp = codePoints[local];
      if (this.isKaraokeWordRunStartCodePoint(cp)) {
         ++local;
         while(local < count) {
            int next = codePoints[local];
            if (this.isKaraokeWordRunContinuationCodePoint(next)) {
               ++local;
            } else if (this.isKaraokeWordJoinerCodePoint(next) && local + 1 < count && this.isKaraokeWordRunContinuationCodePoint(codePoints[local + 1])) {
               ++local;
            } else {
               break;
            }
         }

         while(local < count && this.isKaraokeTrailingWordPunctuationCodePoint(codePoints[local])) {
            ++local;
         }

         while(local < count && this.isKaraokeGlyphWhitespaceCodePoint(codePoints[local])) {
            ++local;
         }
      } else if (this.isKaraokeGlyphWhitespaceCodePoint(cp)) {
         do {
            ++local;
         } while(local < count && this.isKaraokeGlyphWhitespaceCodePoint(codePoints[local]));
      } else {
         ++local;
      }

      return local;
   }

   private boolean isKaraokeWordRunStartCodePoint(int cp) {
      if (Character.isDigit(cp)) {
         return true;
      }

      if (!Character.isLetter(cp)) {
         return false;
      }

      Character.UnicodeScript script = Character.UnicodeScript.of(cp);
      return script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.GREEK || script == Character.UnicodeScript.CYRILLIC;
   }

   private boolean isKaraokeWordRunContinuationCodePoint(int cp) {
      int type = Character.getType(cp);
      return type == Character.NON_SPACING_MARK
            || type == Character.ENCLOSING_MARK
            || type == Character.COMBINING_SPACING_MARK
            || this.isKaraokeWordRunStartCodePoint(cp);
   }

   private boolean isKaraokeWordJoinerCodePoint(int cp) {
      return cp == 39 || cp == 8217 || cp == 700 || cp == 45 || cp == 8208 || cp == 8209 || cp == 46 || cp == 47 || cp == 38;
   }

   private boolean isKaraokeTrailingWordPunctuationCodePoint(int cp) {
      return cp == 33
            || cp == 34
            || cp == 37
            || cp == 41
            || cp == 44
            || cp == 46
            || cp == 58
            || cp == 59
            || cp == 63
            || cp == 93
            || cp == 125
            || cp == 161
            || cp == 191
            || cp == 8217
            || cp == 8221
            || cp == 8230
            || cp == 12289
            || cp == 12290
            || cp == 65281
            || cp == 65292
            || cp == 65306
            || cp == 65307
            || cp == 65311
            || cp == 65373
            || cp == 65341;
   }

   private boolean isKaraokeGlyphWhitespaceCodePoint(int cp) {
      return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
   }

   @Nullable
   private KaraokeTimeline buildMappedTranslationKaraokeTimeline(@NonNull KaraokeTimeline sourceTimeline, @NonNull String translationText) {
      String text = this.normalizeLyricLineText(translationText);
      if (TextUtils.isEmpty(text)) {
         return null;
      }

      int[] translationCodePoints = text.codePoints().toArray();
      int visibleTranslationCount = this.countVisibleCodePoints(translationCodePoints);
      int tokenCount = Math.min(sourceTimeline.tokenTimeMs.length, sourceTimeline.tokenEndCodePoint.length);
      if (tokenCount <= 1 || visibleTranslationCount <= 1) {
         return null;
      }

      int totalSourceVisible = 0;
      for(int i = 0; i < tokenCount && i < sourceTimeline.tokenVisibleCodePointCount.length; ++i) {
         totalSourceVisible += Math.max(0, sourceTimeline.tokenVisibleCodePointCount[i]);
      }

      long[] mappedTimeMs = new long[tokenCount];
      int[] mappedEndCodePoint = new int[tokenCount];
      int cumulativeSourceVisible = 0;

      for(int i = 0; i < tokenCount; ++i) {
         mappedTimeMs[i] = sourceTimeline.tokenTimeMs[i];
         if (totalSourceVisible > 0) {
            int visibleCount = i < sourceTimeline.tokenVisibleCodePointCount.length ? Math.max(0, sourceTimeline.tokenVisibleCodePointCount[i]) : 0;
            cumulativeSourceVisible += visibleCount;
            int visibleEnd = Math.round((float)visibleTranslationCount * (float)cumulativeSourceVisible / (float)totalSourceVisible);
            mappedEndCodePoint[i] = this.resolveCodePointEndForVisibleCount(translationCodePoints, visibleEnd);
         } else {
            int visibleEnd = Math.round((float)visibleTranslationCount * (float)(i + 1) / (float)tokenCount);
            mappedEndCodePoint[i] = this.resolveCodePointEndForVisibleCount(translationCodePoints, visibleEnd);
         }
      }

      mappedEndCodePoint[tokenCount - 1] = translationCodePoints.length;
      ArrayList<Long> compactTimeMs = new ArrayList<>(tokenCount);
      ArrayList<Integer> compactEndCodePoint = new ArrayList<>(tokenCount);
      int lastEnd = 0;
      long lastTime = Long.MIN_VALUE;
      for(int i = 0; i < tokenCount; ++i) {
         int end = Math.max(0, Math.min(translationCodePoints.length, mappedEndCodePoint[i]));
         if (end > lastEnd) {
            long time = mappedTimeMs[i];
            if (!compactTimeMs.isEmpty() && time < lastTime) {
               time = lastTime;
            }

            compactTimeMs.add(time);
            compactEndCodePoint.add(end);
            lastEnd = end;
            lastTime = time;
         }
      }

      KaraokeTimeline mapped = this.buildKaraokeTimeline(compactTimeMs, compactEndCodePoint, text);
      // The translation's last word is held as long as the line's.
      if (mapped != null) mapped.terminalEndMs = sourceTimeline.terminalEndMs;
      return mapped;
   }

   private int countVisibleCodePoints(@NonNull int[] codePoints) {
      int count = 0;
      for(int i = 0; i < codePoints.length; ++i) {
         if (!Character.isWhitespace(codePoints[i])) {
            ++count;
         }
      }

      return count;
   }

   private int resolveCodePointEndForVisibleCount(@NonNull int[] codePoints, int visibleEnd) {
      if (visibleEnd <= 0) {
         return 0;
      }

      int visibleSeen = 0;
      for(int i = 0; i < codePoints.length; ++i) {
         if (!Character.isWhitespace(codePoints[i])) {
            ++visibleSeen;
            if (visibleSeen >= visibleEnd) {
               int end = i + 1;
               while(end < codePoints.length && Character.isWhitespace(codePoints[end])) {
                  ++end;
               }

               return end;
            }
         }
      }

      return codePoints.length;
   }

   @NonNull
   private String normalizeTimedSegment(@Nullable String segment) {
      return TextUtils.isEmpty(segment) ? "" : segment.replace('\ufeff', ' ').replace('\t', ' ');
   }

   @NonNull
   private String normalizeLyricLineText(@Nullable String text) {
      if (TextUtils.isEmpty(text)) {
         return "";
      } else {
         String normalized = text.replace('\ufeff', ' ').replace('\t', ' ');
         int start = 0;
         int end = normalized.length();

         while(start < end) {
            int cp = normalized.codePointAt(start);
            if (!this.isLineEdgeWhitespace(cp)) {
               break;
            }

            start += Character.charCount(cp);
         }

         while(end > start) {
            int cp = normalized.codePointBefore(end);
            if (!this.isLineEdgeWhitespace(cp)) {
               break;
            }

            end -= Character.charCount(cp);
         }

         return start == 0 && end == normalized.length() ? normalized : normalized.substring(start, end);
      }
   }

   private boolean shouldSkipLyricLineText(@Nullable String text) {
      String normalized = this.normalizeLyricLineText(text);
      return TextUtils.isEmpty(normalized)
            || ".".equals(normalized)
            || LyricLineSanitizer.isStandaloneSlashPlaceholder(normalized);
   }

   private int countLeadingLineEdgeWhitespaceCodePoints(@Nullable String text) {
      if (TextUtils.isEmpty(text)) {
         return 0;
      } else {
         int count = 0;
         int index = 0;

         while(index < text.length()) {
            int cp = text.codePointAt(index);
            if (!this.isLineEdgeWhitespace(cp)) {
               break;
            }

            ++count;
            index += Character.charCount(cp);
         }

         return count;
      }
   }

   @NonNull
   private List<Integer> adjustTokenEndCodePointsForTrim(@NonNull List<Integer> tokenEndCodePoint, int leadingTrimmedCodePoints, @NonNull String trimmedLineText) {
      int lineCodePointCount = trimmedLineText.codePointCount(0, trimmedLineText.length());
      ArrayList<Integer> adjusted = new ArrayList<>(tokenEndCodePoint.size());

      for(int i = 0; i < tokenEndCodePoint.size(); ++i) {
         int end = (Integer)tokenEndCodePoint.get(i) - Math.max(0, leadingTrimmedCodePoints);
         if (end < 0) {
            end = 0;
         }

         if (end > lineCodePointCount) {
            end = lineCodePointCount;
         }

         adjusted.add(end);
      }

      return adjusted;
   }

   private boolean isLineEdgeWhitespace(int cp) {
      return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
   }

   private boolean hasVisibleTimedSegmentContent(@Nullable String segment) {
      if (TextUtils.isEmpty(segment)) {
         return false;
      } else {
         int[] cps = segment.codePoints().toArray();

         for(int i = 0; i < cps.length; ++i) {
            if (!Character.isWhitespace(cps[i])) {
               return true;
            }
         }

         return false;
      }
   }

   private void refreshNonLyricHint(long renderPositionMs) {
      if (this.tickerEnabled && !this.timedNonLyricLines.isEmpty()) {
         int index = this.findNonLyricHintIndex(renderPositionMs + 140L);
         if (index >= 0 && index < this.timedNonLyricLines.size()) {
            TimedLine line = (TimedLine)this.timedNonLyricLines.get(index);
            long dt = renderPositionMs - line.timeMs;
            if (dt >= -140L && dt <= 2200L) {
               if (!TextUtils.equals(this.currentNonLyricHintText, line.text)) {
                  this.currentNonLyricHintText = line.text;
                  this.nonLyricHintView.setTextContent(line.text);
                  this.requestLayout();
               }

               float alpha = 0.68F;
               if (dt < 0L) {
                  alpha *= this.clampAlpha((float)(dt + 140L) / 140.0F);
               } else if (dt > 1940L) {
                  alpha *= 1.0F - this.clampAlpha((float)(dt - 1940L) / 260.0F);
               }

               this.nonLyricHintView.setAlpha(alpha);
               if (this.nonLyricHintView.getVisibility() != 0) {
                  this.nonLyricHintView.setVisibility(0);
               }

            } else {
               this.hideNonLyricHintView();
	            }
	         } else {
            this.hideNonLyricHintView();
         }
      } else {
         this.hideNonLyricHintView();
      }
   }

   private void hideNonLyricHintView() {
      this.currentNonLyricHintText = null;
      if (this.nonLyricHintView.getVisibility() != 8 || this.nonLyricHintView.getAlpha() != 0.0F) {
         this.nonLyricHintView.setAlpha(0.0F);
         this.nonLyricHintView.setVisibility(8);
      }

   }

   private int findNonLyricHintIndex(long timeMs) {
      int low = 0;
      int high = this.timedNonLyricLines.size() - 1;
      int answer = -1;

      while(low <= high) {
         int mid = low + high >>> 1;
         long stamp = ((TimedLine)this.timedNonLyricLines.get(mid)).timeMs;
         if (stamp <= timeMs) {
            answer = mid;
            low = mid + 1;
         } else {
            high = mid - 1;
         }
      }

      return answer;
   }

   /**
    * Recognizes a standalone singer/role declaration without sharing the existing credit-line
    * classifier. A performer marker must consume the complete line and end in a colon; optional
    * matching brackets may wrap either the declaration or the name itself.
    */
   @Nullable
   private String extractPerformerMarkerLabel(@Nullable String text) {
      String normalized = this.normalizeLyricLineText(text);
      if (TextUtils.isEmpty(normalized)) return null;

      String declaration = this.stripMatchingPerformerWrappers(normalized);
      if (TextUtils.isEmpty(declaration)) return null;
      int end = declaration.length();
      while(end > 0 && this.isLineEdgeWhitespace(declaration.codePointBefore(end))) {
         end -= Character.charCount(declaration.codePointBefore(end));
      }
      if (end <= 0) return null;
      char terminal = declaration.charAt(end - 1);
      if (terminal != ':' && terminal != '：') return null;

      String head = this.stripMatchingPerformerWrappers(
            declaration.substring(0, end - 1).trim()
      );
      if (TextUtils.isEmpty(head) || this.findColonIndex(head) >= 0) return null;
      int codePointCount = head.codePointCount(0, head.length());
      if (codePointCount <= 0 || codePointCount > 40) return null;

      String simplified = this.simplifyMetaToken(head);
      if (TextUtils.isEmpty(simplified)
            || this.isPerformerMetadataHead(simplified)
            || this.isPerformerSectionHead(simplified)
            || !this.isLikelyPerformerLabel(head, simplified)) {
         return null;
      }

      String display = LyricRowWrapper.collapseSpaces(head).trim();
      if ("合".equals(display)) return "合唱";
      return TextUtils.isEmpty(display) ? null : display;
   }

   @NonNull
   private String stripMatchingPerformerWrappers(@Nullable String value) {
      String result = value == null ? "" : value.trim();
      boolean stripped = true;
      while(stripped && result.length() >= 2) {
         stripped = false;
         char first = result.charAt(0);
         char last = result.charAt(result.length() - 1);
         if (this.isMatchingPerformerWrapper(first, last)) {
            result = result.substring(1, result.length() - 1).trim();
            stripped = true;
         }
      }
      return result;
   }

   private boolean isMatchingPerformerWrapper(char first, char last) {
      return first == '(' && last == ')'
            || first == '（' && last == '）'
            || first == '[' && last == ']'
            || first == '【' && last == '】'
            || first == '〔' && last == '〕'
            || first == '「' && last == '」'
            || first == '『' && last == '』';
   }

   private boolean isPerformerMetadataHead(@NonNull String simplifiedHead) {
      for(String keyword : PERFORMER_METADATA_HEAD_KEYWORDS) {
         String simplifiedKeyword = this.simplifyMetaToken(keyword);
         boolean exactOnly = simplifiedKeyword.codePointCount(0, simplifiedKeyword.length()) == 1;
         if (!TextUtils.isEmpty(simplifiedKeyword)
               && (simplifiedHead.equals(simplifiedKeyword)
               || !exactOnly && simplifiedHead.startsWith(simplifiedKeyword))) {
            return true;
         }
      }
      return false;
   }

   private boolean isPerformerSectionHead(@NonNull String simplifiedHead) {
      for(String keyword : PERFORMER_SECTION_HEAD_KEYWORDS) {
         String simplifiedKeyword = this.simplifyMetaToken(keyword);
         if (!TextUtils.isEmpty(simplifiedKeyword)
               && (simplifiedHead.equals(simplifiedKeyword)
               || simplifiedHead.startsWith(simplifiedKeyword))) {
            return true;
         }
      }
      return false;
   }

   private boolean isLikelyPerformerLabel(@NonNull String head,
                                          @NonNull String simplifiedHead) {
      if (this.isKnownPerformerRole(simplifiedHead)) return true;
      String[] segments = head.split("[/／、,&＆+＋·•・]+");
      if (segments.length == 0 || segments.length > 8) return false;
      for(String segment : segments) {
         if (!this.isLikelyPerformerNameSegment(segment.trim())) return false;
      }
      return true;
   }

   private boolean isKnownPerformerRole(@NonNull String simplifiedHead) {
      switch(simplifiedHead) {
         case "合":
         case "合唱":
         case "齐唱":
         case "对唱":
         case "独唱":
         case "轮唱":
         case "全体":
         case "众人":
         case "男":
         case "男声":
         case "女":
         case "女声":
         case "童声":
         case "主唱":
         case "领唱":
         case "chorus":
         case "choir":
         case "together":
         case "all":
         case "both":
         case "duet":
         case "solo":
         case "male":
         case "female":
         case "man":
         case "woman":
         case "group":
         case "ensemble":
         case "everyone":
         case "lead":
            return true;
         default:
            return false;
      }
   }

   private boolean isLikelyPerformerNameSegment(@Nullable String segment) {
      if (TextUtils.isEmpty(segment)) return false;
      int[] codePoints = segment.codePoints().toArray();
      if (codePoints.length == 0 || codePoints.length > 32) return false;
      int cjkCount = 0;
      int letterOrDigitCount = 0;
      int wordCount = 0;
      boolean insideWord = false;
      for(int cp : codePoints) {
         boolean cjk = cp >= 0x3400 && cp <= 0x9FFF;
         boolean word = cjk || Character.isLetterOrDigit(cp);
         if (cjk) ++cjkCount;
         if (word) {
            ++letterOrDigitCount;
            if (!insideWord) ++wordCount;
            insideWord = true;
         } else if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
            insideWord = false;
         } else if (cp == '-' || cp == '‐' || cp == '‑' || cp == '—'
               || cp == '\'' || cp == '’' || cp == '.' || cp == '．' || cp == '_') {
            insideWord = false;
         } else {
            return false;
         }
      }
      if (letterOrDigitCount == 0) return false;
      if (cjkCount > 0) return codePoints.length <= 10;
      return wordCount > 0 && wordCount <= 5;
   }

   private boolean isLikelyNonLyricLine(@Nullable String text) {
      if (TextUtils.isEmpty(text)) {
         return false;
      } else {
         String normalized = text.trim();
         if (TextUtils.isEmpty(normalized)) {
            return false;
         } else {
            String lower = normalized.toLowerCase(Locale.ROOT);

            for(String phrase : NON_LYRIC_PHRASE_KEYWORDS) {
               if (lower.contains(phrase)) {
                  return true;
               }
            }

            int colonIndex = this.findColonIndex(normalized);
            if (colonIndex > 0 && colonIndex <= 16) {
               String head = this.simplifyMetaToken(normalized.substring(0, colonIndex));
               if (this.isLikelyNonLyricHead(head)) {
                  return true;
               }
            }

            return false;
         }
      }
   }

   private int findColonIndex(@NonNull String text) {
      int ascii = text.indexOf(58);
      int cjk = text.indexOf(65306);
      if (ascii < 0) {
         return cjk;
      } else {
         return cjk < 0 ? ascii : Math.min(ascii, cjk);
      }
   }

   private boolean isLikelyNonLyricHead(@Nullable String head) {
      if (TextUtils.isEmpty(head)) {
         return false;
      } else {
         String lower = head.toLowerCase(Locale.ROOT);

         for(String keyword : NON_LYRIC_HEAD_KEYWORDS) {
            String token = this.simplifyMetaToken(keyword);
            if (!TextUtils.isEmpty(token) && (lower.equals(token) || lower.contains(token) || token.contains(lower))) {
               return true;
            }
         }

         return false;
      }
   }

   @NonNull
   private String simplifyMetaToken(@Nullable String text) {
      if (TextUtils.isEmpty(text)) {
         return "";
      } else {
         StringBuilder sb = new StringBuilder(text.length());

         for(int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
               sb.append(Character.toLowerCase(c));
            } else if (c >= 19968 && c <= '鿿') {
               sb.append(c);
            }
         }

         return sb.toString();
      }
   }

   @NonNull
   private String normalizeNonLyricHintText(@Nullable String text) {
      if (TextUtils.isEmpty(text)) {
         return "";
      } else {
         String normalized;
         for(normalized = text.trim().replace('\t', ' '); normalized.contains("  "); normalized = normalized.replace("  ", " ")) {
         }

         int colon = this.findColonIndex(normalized);
         if (colon > 0 && colon < normalized.length() - 1) {
            String head = normalized.substring(0, colon).trim();
            String tail = normalized.substring(colon + 1).trim();
            normalized = head + "：" + tail;
         }

         if (normalized.length() > 28) {
            normalized = normalized.substring(0, 27) + "…";
         }

         return normalized;
      }
   }

   public void setTickerEnabled(boolean enabled) {
      if (this.tickerEnabled != enabled) {
	         this.tickerEnabled = enabled;
	         if (!this.tickerEnabled) {
	            this.playbackRunning = false;
	            this.finishBrowseHandoff();
	            this.manualTouchDown = false;
	            this.cancelScheduledManualScrollResume();
	            this.stopManualScrollFling();
	            this.recycleManualVelocityTracker();
	            this.manualScrollActive = false;
	            this.syncPassedReveal();
	            this.manualScrollDragging = false;
	            this.manualScrollNoBlur = false;
	            this.stopTimedLyricsFrameLoop();
	            this.stopTrackAnimator();
	            this.clearRowLagAnimations();
	            this.refreshPrepCountdownRows(this.resolveRenderPositionMs());
	            this.hideNonLyricHintView();
         } else {
            this.rebuildForTextStyleIfPending(true);
            this.reportedUptimeMs = SystemClock.uptimeMillis();
            this.resolveAndApplyActiveSource(true);
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }

      }
   }

   protected void onAttachedToWindow() {
      super.onAttachedToWindow();
      if(this.rowBuildActive)android.view.Choreographer.getInstance().postFrameCallback(this.rowBuildFrame);
      if (!this.lagChain.isNative()) {
         this.lagChain = new LyricLagChain((float)this.rowHeightPx);
         if (this.lyricsStyleStore != null) this.lagChain.setGain(this.lyricsStyleStore.getPullScale());
      }
      if (this.lyricsStyleStore != null) {
         this.lyricsStyleStore.addListener(this.lyricsStyleListener);
         this.applyLyricsStyle();
      }
      this.rebuildForTextStyleIfPending(this.tickerEnabled || this.compactPlaybackClockEnabled);
      this.scheduleTimedLyricsFrameLoopIfNeeded();
   }

	   protected void onDetachedFromWindow() {
	      this.cancelTranslationToggleAnimator();
	      this.finishBrowseHandoff();
	      this.manualTouchDown = false;
	      this.cancelScheduledManualScrollResume();
	      this.stopManualScrollFling();
	      this.recycleManualVelocityTracker();
	      this.manualScrollActive = false;
	      this.syncPassedReveal();
	      this.manualScrollDragging = false;
	      this.manualScrollNoBlur = false;
      this.hideNonLyricHintView();
      this.stopTimedLyricsFrameLoop();
      this.clearRowLagAnimations();
      this.lagChain.release();
      if (this.lyricsStyleStore != null) this.lyricsStyleStore.removeListener(this.lyricsStyleListener);
      if (this.lyricsStyleRebuildPosted) {
         // The posted rebuild would not run while detached: it runs on the next attach instead.
         this.removeCallbacks(this.lyricsStyleRebuild);
         this.lyricsStyleRebuildPosted = false;
         this.lyricsStyleRebuildPending = true;
      }
      android.view.Choreographer.getInstance().removeFrameCallback(this.rowBuildFrame);
      super.onDetachedFromWindow();
   }

   public void setPlaybackState(long positionMs, boolean playing) {
      this.setPlaybackState(positionMs, playing, false);
   }

   public void setPlaybackState(long positionMs, boolean playing, boolean forcePosition) {
      this.setPlaybackState(positionMs, playing, forcePosition, 1.0F);
   }

   public void setPlaybackState(long positionMs, boolean playing, boolean forcePosition, float playbackSpeed) {
      this.setPlaybackStateInternal(positionMs, playing, forcePosition, playbackSpeed, false);
   }

   /** Keeps the lyric clock interpolating even while the full ticker UI is hidden. */
   public void setCompactPlaybackState(long positionMs, boolean playing, float playbackSpeed) {
      this.setPlaybackStateInternal(positionMs, playing, false, playbackSpeed, true);
   }

   /** Compact-clock variant used when a seek or media replacement must snap immediately. */
   public void setCompactPlaybackState(long positionMs,
                                       boolean playing,
                                       boolean forcePosition,
                                       float playbackSpeed) {
      this.setPlaybackStateInternal(positionMs, playing, forcePosition, playbackSpeed, true);
   }

   private void setPlaybackStateInternal(long positionMs,
                                         boolean playing,
                                         boolean forcePosition,
                                         float playbackSpeed,
                                         boolean interpolateWhileTickerHidden) {
      this.rebuildForTextStyleIfPending(this.tickerEnabled || interpolateWhileTickerHidden);
      long now = SystemClock.uptimeMillis();
      long safePositionMs = Math.max(0L, positionMs - this.lyricsDelayMs);
      float safePlaybackSpeed = sanitizePlaybackSpeed(playbackSpeed);
      long previousRenderPositionMs = this.resolveRenderPositionMs(now);
      long syncDriftMs = safePositionMs - previousRenderPositionMs;
      boolean canSmoothSyncDrift = !forcePosition
            && (this.tickerEnabled || interpolateWhileTickerHidden)
            && this.playbackRunning
            && playing
            && !this.progressScrubbingActive
            && this.reportedUptimeMs > 0L
            && Math.abs(syncDriftMs) <= PLAYBACK_VISUAL_SYNC_SNAP_MS;
      boolean positionDiscontinuous = !canSmoothSyncDrift
            && (forcePosition || Math.abs(syncDriftMs) > PLAYBACK_VISUAL_SYNC_SNAP_MS);
      if (positionDiscontinuous) {
         this.clearTimedVisualProgressState();
         // 跨度超过吸附阈值就是一次 seek/拖动：视觉时间的单调记忆必须清掉，否则会卡在旧位置。
         this.lastVisualPositionMs = Long.MIN_VALUE;
         this.frameRenderPositionMs = Long.MIN_VALUE;
      }

      if (canSmoothSyncDrift) {
         long correctionMs = Math.round((float)syncDriftMs * PLAYBACK_VISUAL_SYNC_CORRECTION_RATIO);
         correctionMs = Math.max(-PLAYBACK_VISUAL_SYNC_MAX_STEP_MS, Math.min(PLAYBACK_VISUAL_SYNC_MAX_STEP_MS, correctionMs));
         this.reportedPlaybackPositionMs = Math.max(0L, previousRenderPositionMs + correctionMs);
      } else {
         this.reportedPlaybackPositionMs = safePositionMs;
      }

      this.reportedPlaybackSpeed = safePlaybackSpeed;
      this.playbackRunning = playing;
      this.compactPlaybackClockEnabled = interpolateWhileTickerHidden;
      if(this.rowBuildActive){this.reportedUptimeMs=now;return;}
      if (this.manualScrollActive) {
         this.reportedUptimeMs = now;
         if (!playing || this.progressScrubbingActive) {
            this.cancelScheduledManualScrollResume();
            this.stopTimedLyricsFrameLoop();
         } else {
            this.scheduleManualScrollResume();
         }

         // Browsing only holds the track: the highlight keeps following the song.
         if (this.tickerEnabled) {
            this.resolveAndApplyActiveSource(this.progressScrubbingActive);
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }
      } else {
         if (!playing || this.progressScrubbingActive) {
            this.stopTimedLyricsFrameLoop();
         }

         this.reportedUptimeMs = now;
         if (this.tickerEnabled) {
            this.resolveAndApplyActiveSource(this.progressScrubbingActive);
            this.scheduleTimedLyricsFrameLoopIfNeeded();
         }
      }
   }

   /**
    * A seek (a tapped lyric line, a progress jump): land on the new line at once. The clock is
    * reset, the scroll animator is cancelled and every row's lag chain is cleared, so no spring
    * keeps riding the jump for the next seconds.
    */
   public void snapToPosition(long positionMs, boolean playing) {
      long now = SystemClock.uptimeMillis();
      this.reportedPlaybackPositionMs = Math.max(0L, positionMs - this.lyricsDelayMs);
      this.reportedPlaybackSpeed = 1.0F;
      this.playbackRunning = playing;
      this.reportedUptimeMs = now;
      this.positionDiscontinuity();
      this.scheduleTimedLyricsFrameLoopIfNeeded();
   }

   /** Forces the rows and the track onto the freshly reported position without animating. */
   private void positionDiscontinuity() {
      this.clearTimedVisualProgressState();
      // 真 seek：允许视觉时间往回。
      this.lastVisualPositionMs = Long.MIN_VALUE;
      // 本帧统一时间也必须立刻失效，否则这一帧还会用跳转前的时间算位置。
      this.frameRenderPositionMs = Long.MIN_VALUE;
      this.stopTrackAnimator();
      this.clearRowLagAnimations();
      if (this.rowBuildActive) return;
      if (this.tickerEnabled) {
         this.resolveAndApplyActiveSource(true);
      } else {
         this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
      }
   }

   public boolean hasTranslationContent() {
      return this.hasTranslationContent;
   }

   public boolean isTranslationVisible() {
      return this.translationVisible;
   }

   public void setOnTranslationStateChangeListener(@Nullable OnTranslationStateChangeListener listener) {
      this.translationStateChangeListener = listener;
      this.dispatchTranslationStateChangedIfNeeded();
   }

   public void setOnRowsReadyListener(@Nullable OnRowsReadyListener listener) {
      this.rowsReadyListener = listener;
   }

   public void setOnLyricsErrorListener(@Nullable Runnable listener) {
      this.lyricsErrorListener = listener;
   }

   public void setOnLyricSeekListener(@Nullable OnLyricSeekListener listener) {
      this.lyricSeekListener = listener;
   }

   public void setOnBlankTapListener(@Nullable Runnable listener) {
      this.blankTapListener = listener;
   }

   public void setWideAnchorMode(boolean enabled) {
      if (this.wideAnchorMode != enabled) {
         this.wideAnchorMode = enabled;
         if (!this.manualScrollActive && (this.trackAnimator == null || !this.trackAnimator.isRunning())) {
            this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
            this.invalidate();
         }

      }
   }

   private void setCenterAnchor(boolean enabled) {
      if (this.centerAnchor == enabled) {
         return;
      }
      this.centerAnchor = enabled;
      // Passed lines come back (or leave) and the lines move to the new resting place at once.
      this.appliedFocusGeometrySignature = Long.MIN_VALUE;
      this.refreshRowAlphaState(this.resolveRenderPositionMs());
      this.refreshRowContentPresentationScale();
      if (!this.manualScrollActive && (this.trackAnimator == null || !this.trackAnimator.isRunning())) {
         this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
      } else {
         this.trackContainer.setTranslationY(this.clampTrackTranslationY(this.trackContainer.getTranslationY()));
      }
      this.refreshRowEdgeFadeState();
      this.invalidate();
   }

   public boolean hasPreparedRows() {
      return !this.rowBuildActive && !this.rowHolders.isEmpty();
   }

   /** New lyrics text is still being parsed; the rows on screen still show the previous text. */
   public boolean isLyricsParsePending() {
      return this.lyricsParseInFlight;
   }

   /**
    * How far the lyrics have entered: 0 hidden, 1 in place. In between, every visible line is
    * offset below its place and faded by its own share of the run, the upper lines leading, and
    * rises in with a slight overshoot. Leaving runs the same curve backwards, so a reversal at
    * any moment continues each line from exactly where it is. The view itself stays opaque: no
    * group alpha, so no offscreen layer for the whole lyrics area while it plays.
    */
   public float getPresentationProgress() {
      return this.presentationProgress;
   }

   public boolean isPresentationAnimating() {
      return this.presentationAnimator != null;
   }

   public void setPresentationProgress(float progress) {
      this.cancelPresentationAnimator();
      this.presentationTarget = this.clampAlpha(progress);
      this.presentationProgress = this.presentationTarget;
      this.applyPresentationToRows();
   }

   /** Moves toward shown or hidden from wherever the lines are now; endAction runs only on arrival. */
   public void animatePresentation(boolean show, @Nullable final Runnable endAction) {
      final float target = show ? 1.0F : 0.0F;
      if (this.presentationAnimator != null && Math.abs(this.presentationTarget - target) < 0.001F) {
         this.presentationEndAction = endAction;
         return;
      }

      this.cancelPresentationAnimator();
      this.presentationTarget = target;
      float start = this.presentationProgress;
      float distance = Math.abs(target - start);
      if (distance < 0.001F) {
         this.presentationProgress = target;
         this.applyPresentationToRows();
         if (endAction != null) {
            endAction.run();
         }
         return;
      }

      long fullDurationMs = show ? PRESENTATION_ENTER_DURATION_MS : PRESENTATION_EXIT_DURATION_MS;
      final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(start, target);
      animator.setDuration(Math.max(90L, Math.round((float)fullDurationMs * distance)));
      animator.setInterpolator(new LinearInterpolator());
      animator.addUpdateListener((a) -> {
         if (this.presentationAnimator != animator) {
            return;
         }

         this.presentationProgress = (Float)a.getAnimatedValue();
         this.applyPresentationToRows();
      });
      animator.addListener(new AnimatorListenerAdapter() {
         private boolean cancelled;

         public void onAnimationCancel(Animator animation) {
            this.cancelled = true;
         }

         public void onAnimationEnd(Animator animation) {
            if (this.cancelled || NowPlayingLyricsTickerView.this.presentationAnimator != animator) {
               return;
            }

            NowPlayingLyricsTickerView.this.presentationAnimator = null;
            NowPlayingLyricsTickerView.this.presentationProgress = target;
            NowPlayingLyricsTickerView.this.applyPresentationToRows();
            Runnable action = NowPlayingLyricsTickerView.this.presentationEndAction;
            NowPlayingLyricsTickerView.this.presentationEndAction = null;
            if (action != null) {
               action.run();
            }
         }
      });
      this.presentationEndAction = endAction;
      this.presentationAnimator = animator;
      animator.start();
   }

   private void cancelPresentationAnimator() {
      ValueAnimator animator = this.presentationAnimator;
      this.presentationAnimator = null;
      this.presentationEndAction = null;
      if (animator != null) {
         animator.cancel();
      }
   }

   private void applyPresentationToRows() {
      float progress = this.presentationProgress;
      boolean settled = progress >= 0.9999F;
      int viewportTop = this.getPaddingTop();
      float viewportHeight = (float)Math.max(1, this.getHeight() - this.getPaddingTop() - this.getPaddingBottom());
      float trackY = (float)this.trackContainer.getTop() + this.trackContainer.getTranslationY();
      float risePx = this.presentationRisePx;

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         if (settled) {
            holder.row.setPresentationTransform(0.0F, 1.0F);
            continue;
         }

         float rowCenter = trackY + (float)(holder.top + holder.bottom) * 0.5F + holder.row.getTranslationY();
         float order = this.clampAlpha((rowCenter - (float)viewportTop) / viewportHeight);
         float local = this.clampAlpha((progress - PRESENTATION_STAGGER * order) / (1.0F - PRESENTATION_STAGGER));
         float rise = presentationRiseCurve(local);
         float fade = this.clampAlpha(local / 0.55F);
         fade = fade * fade * (3.0F - 2.0F * fade);
         holder.row.setPresentationTransform((1.0F - rise) * risePx, fade);
      }
   }

   /** Ease-out with a small overshoot (about 4%): the line lands a touch high and settles. */
   private static float presentationRiseCurve(float t) {
      float u = t - 1.0F;
      return 1.0F + (PRESENTATION_OVERSHOOT + 1.0F) * u * u * u + PRESENTATION_OVERSHOOT * u * u;
   }

   @Override
   public void setVisibility(int visibility) {
      super.setVisibility(visibility);
      if (visibility == GONE && this.presentationTarget >= 0.999F && this.presentationAnimator == null) {
         return;
      }

      if (visibility == GONE) {
         // Hidden for good: the next show starts from lines in place unless a reveal says otherwise.
         this.setPresentationProgress(1.0F);
      }
   }

   public void prepareForRevealFrame(@Nullable Runnable onPrepared) {
      if (this.rowBuildActive) { this.rowBuildOnPrepared=onPrepared;return; }
      if (this.rowHolders.isEmpty()) {
         if (onPrepared != null) {
            onPrepared.run();
         }

      } else if (this.getWidth() > 0 && this.getHeight() > 0) {
         this.stopTrackAnimator();
         this.clearSourceAlphaTransition();
         this.clearRowLagAnimations();
         this.resolveAndApplyActiveSource(true);
         this.updateDynamicRowGeometry();
         int width = Math.max(0, this.getWidth() - this.getPaddingLeft() - this.getPaddingRight());
         int height = Math.max(0, this.getHeight() - this.getPaddingTop() - this.getPaddingBottom());
         if (width > 0 && height > 0) {
            int rowWidthSpec = this.makeRowWidthMeasureSpec(width);

            for(int i = 0; i < this.rowHolders.size(); ++i) {
               RowHolder holder = (RowHolder)this.rowHolders.get(i);
               int rowHeightSpec = this.makeRowHeightMeasureSpec(holder.bottom - holder.top);
               holder.row.measure(rowWidthSpec, rowHeightSpec);
            }

            this.lastRowsMeasureWidthPx = width;
            this.trackContainer.measure(MeasureSpec.makeMeasureSpec(width, 1073741824), MeasureSpec.makeMeasureSpec(Math.max(1, this.contentHeightPx), 1073741824));
            this.layoutDynamicRowsIfPossible();
            this.layoutNonLyricHintIfPossible();
            if (this.trackAnimator == null || !this.trackAnimator.isRunning()) {
               this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
            }
         }

         long renderPositionMs = this.resolveRenderPositionMs();
         this.refreshRowColors();
         this.refreshRowAlphaState(renderPositionMs);
         this.refreshPrepCountdownRows(renderPositionMs);
         this.refreshActiveKaraokeHighlight(renderPositionMs);

         if (onPrepared != null) {
            this.postOnAnimation(onPrepared);
         }

      } else {
         if (onPrepared != null) {
            this.post(onPrepared);
         }

      }
   }

   public void setTranslationVisible(boolean visible, boolean animate) {
      if (this.translationVisible != visible || this.translationToggleAnimator != null) {
         this.translationVisible = visible;
         this.dispatchTranslationStateChangedIfNeeded();
         float targetProgress = visible ? 1.0F : 0.0F;
         if (!this.hasTranslationContent) {
            this.cancelTranslationToggleAnimator();
            this.translationVisibilityProgress = targetProgress;
            this.setAllTranslationRowProgress(targetProgress);
            this.rebuildRows();
            this.resolveAndApplyActiveSource(true);
            this.invalidate();
         } else if (animate && this.isShown() && this.getWidth() > 0 && this.getHeight() > 0 && !this.rowHolders.isEmpty()) {
            this.animateTranslationToggle(targetProgress);
         } else {
            this.cancelTranslationToggleAnimator();
            this.translationVisibilityProgress = targetProgress;
            this.setAllTranslationRowProgress(targetProgress);
            this.rebuildRows();
            this.resolveAndApplyActiveSource(true);
            this.invalidate();
         }
      }
   }

   private void dispatchTranslationStateChangedIfNeeded() {
      if (this.translationStateChangeListener == null) {
         this.lastDispatchedHasTranslationContent = this.hasTranslationContent;
         this.lastDispatchedTranslationVisible = this.translationVisible;
      } else if (this.lastDispatchedHasTranslationContent != this.hasTranslationContent || this.lastDispatchedTranslationVisible != this.translationVisible) {
         this.lastDispatchedHasTranslationContent = this.hasTranslationContent;
         this.lastDispatchedTranslationVisible = this.translationVisible;
         this.translationStateChangeListener.onTranslationStateChanged(this.hasTranslationContent, this.translationVisible);
      }
   }

   private void setAllTranslationRowProgress(float progress) {
      float clamped = this.clampAlpha(progress);
      this.translationGeometryVersion++;

      for(int i = 0; i < this.translationRowProgress.length; ++i) {
         this.translationRowProgress[i] = clamped;
      }

   }

   private float resolveTranslationRowProgressByHolderIndex(int holderIndex) {
      if (holderIndex >= 0 && holderIndex < this.translationIndexByHolder.length) {
         int translationIndex = this.translationIndexByHolder[holderIndex];
         return translationIndex >= 0 && translationIndex < this.translationRowProgress.length ? this.clampAlpha(this.translationRowProgress[translationIndex]) : 0.0F;
      } else {
         return 0.0F;
      }
   }

   protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
      int measuredWidth = resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec);
      int measuredHeight = resolveSize(MeasureSpec.getSize(heightMeasureSpec), heightMeasureSpec);
      this.setMeasuredDimension(measuredWidth, measuredHeight);
      int innerWidth = Math.max(0, measuredWidth - this.getPaddingLeft() - this.getPaddingRight());
      int innerHeight = Math.max(0, measuredHeight - this.getPaddingTop() - this.getPaddingBottom());
      this.updateDynamicRowGeometry();
      if (innerWidth > 0 && innerWidth != this.lastRowsMeasureWidthPx) {
         int rowWidthSpec = this.makeRowWidthMeasureSpec(innerWidth);

         for(int i = 0; i < this.rowHolders.size(); ++i) {
            RowHolder holder = (RowHolder)this.rowHolders.get(i);
            int rowHeightSpec = this.makeRowHeightMeasureSpec(holder.bottom - holder.top);
            holder.row.measure(rowWidthSpec, rowHeightSpec);
         }

         this.lastRowsMeasureWidthPx = innerWidth;
      }

      this.trackContainer.measure(MeasureSpec.makeMeasureSpec(innerWidth, 1073741824), MeasureSpec.makeMeasureSpec(Math.max(1, this.contentHeightPx), 1073741824));
      this.nonLyricHintView.measure(MeasureSpec.makeMeasureSpec(Math.max(1, innerWidth), Integer.MIN_VALUE), MeasureSpec.makeMeasureSpec(Math.max(1, innerHeight), Integer.MIN_VALUE));
      if (innerHeight == 0) {
         this.trackContainer.setTranslationY(0.0F);
      }

   }

   protected void onLayout(boolean changed, int l, int t, int r, int b) {
      int left = this.getPaddingLeft();
      int top = this.getPaddingTop();
      int right = this.getWidth() - this.getPaddingRight();
      int bottom = this.getHeight() - this.getPaddingBottom();
      int width = Math.max(0, right - left);
      int height = Math.max(0, bottom - top);
      if (width > 0 && this.monetMetricsPending) {
         this.monetMetricsPending = false;
         this.lastWrapWidthPx = width;
         this.rebuildForTextStyle();
      }
      if (width <= 0 || width == this.lastWrapWidthPx || this.timedLines.isEmpty() && this.plainLines.isEmpty()) {
         if (width > 0 && width != this.lastRowsMeasureWidthPx) {
            int rowWidthSpec = this.makeRowWidthMeasureSpec(width);

            for(int i = 0; i < this.rowHolders.size(); ++i) {
               RowHolder holder = (RowHolder)this.rowHolders.get(i);
               int rowHeightSpec = this.makeRowHeightMeasureSpec(holder.bottom - holder.top);
               holder.row.measure(rowWidthSpec, rowHeightSpec);
            }

            this.lastRowsMeasureWidthPx = width;
         }

         this.updateDynamicRowGeometry();
         this.trackContainer.measure(MeasureSpec.makeMeasureSpec(width, 1073741824), MeasureSpec.makeMeasureSpec(Math.max(1, this.contentHeightPx), 1073741824));
         this.layoutDynamicRowsIfPossible();
         this.layoutNonLyricHintIfPossible();
         if (!this.manualScrollActive && (this.trackAnimator == null || !this.trackAnimator.isRunning())) {
            this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
         }

         this.refreshRowBlurState();
         this.refreshActiveKaraokeHighlight(this.resolveRenderPositionMs());
         if (height <= 0) {
            this.trackContainer.setTranslationY(0.0F);
         }

         this.refreshRowEdgeFadeState();
      } else {
         this.lastWrapWidthPx = width;
         this.rebuildRows();
      }
   }

   protected void dispatchDraw(@NonNull Canvas canvas) {
      int left = this.getPaddingLeft();
      int top = this.getPaddingTop();
      int right = this.getWidth() - this.getPaddingRight();
      int bottom = this.getHeight() - this.getPaddingBottom();
      if (right > left && bottom > top) {
         long renderPositionMs = this.resolveRenderPositionMs();
         FocusAnchor focusAnchor = this.resolveFocusAnchor(this.resolveFocusSourceIndex(), renderPositionMs);
         this.applyFocusGlyphPulse(focusAnchor, renderPositionMs);
         int save = canvas.save();
         canvas.clipRect(left, top, right, bottom);
         super.dispatchDraw(canvas);
         canvas.restoreToCount(save);
      }
   }

   public void setFocusOverlayView(@Nullable LyricFocusOverlayView overlay) {
      if (this.focusOverlay != overlay) {
         LyricFocusOverlayView old = this.focusOverlay;
         if (old != null && this.focusOverlayWasActive) {
            old.postInvalidateOnAnimation(this.lastFocusDirtyLeft, this.lastFocusDirtyTop,
                  this.lastFocusDirtyRight, this.lastFocusDirtyBottom);
         }
         this.focusOverlay = overlay;
         this.focusOverlayWasActive = false;
      }
   }

   private int resolveFocusSourceIndex() {
      if (this.visualSourceIndex >= 0 && this.visualSourceIndex < this.timedLines.size()) {
         return this.visualSourceIndex;
      }
      return this.activeSourceIndex;
   }

   private boolean hasActiveFocusEffectFrame(long renderPositionMs) {
      int sourceIndex = this.resolveFocusSourceIndex();
      FocusSpec spec = this.resolveFocusSpec(sourceIndex);
      if (spec == null) {
         return false;
      }
      long start = spec.startMs - FOCUS_EFFECT_LEAD_MS;
      return renderPositionMs >= start && renderPositionMs <= spec.endMs;
   }

   @Nullable
   private FocusSpec resolveFocusSpec(int sourceIndex) {
      if (sourceIndex < 0 || sourceIndex >= this.timedLines.size()) {
         return null;
      }
      if (this.focusSpecs == null || this.focusSpecs.length != this.timedLines.size()) {
         this.focusSpecs = new FocusSpec[this.timedLines.size()];
         this.focusResolved = new boolean[this.timedLines.size()];
      }
      if (!this.focusResolved[sourceIndex]) {
         this.focusSpecs[sourceIndex] = this.buildFocusSpec(sourceIndex);
         this.focusResolved[sourceIndex] = true;
      }
      return this.focusSpecs[sourceIndex];
   }

   @Nullable
   private FocusSpec buildFocusSpec(int sourceIndex) {
      TimedLine line = (TimedLine)this.timedLines.get(sourceIndex);
      if (line.prepCountdown || TextUtils.isEmpty(line.text)) {
         return null;
      }
      int[] codePoints = line.text.codePoints().toArray();
      int[] keywordStarts = new int[codePoints.length];
      int[] keywordAnchors = new int[codePoints.length];
      int[] keywordKinds = new int[codePoints.length];
      int keywordCount = 0;
      boolean inParentheses = false;
      for(int i = 0; i < codePoints.length; ) {
         int cp = codePoints[i];
         if (cp == '（' || cp == '(') {
            inParentheses = true;
            ++i;
            continue;
         }
         if (cp == '）' || cp == ')') {
            inParentheses = false;
            ++i;
            continue;
         }
         if (inParentheses) {
            ++i;
            continue;
         }
         int match = this.matchFocusKeyword(codePoints, i);
         if (match == 0) {
            ++i;
            continue;
         }
         int kind = match >>> 8;
         int length = match & 255;
         int anchorOffset = 0;
         if (isLatinWordChar(cp)) {
            // For a Latin keyword rotate a letter near the middle, skipping spaces/punctuation
            // in multi-word phrases such as "love you".
            int center = length / 2;
            if (center < length && isLatinWordChar(codePoints[i + center])) {
               anchorOffset = center;
            } else {
               for(int distance = 1; distance < length; ++distance) {
                  int left = center - distance;
                  if (left >= 0 && isLatinWordChar(codePoints[i + left])) {
                     anchorOffset = left;
                     break;
                  }
                  int right = center + distance;
                  if (right < length && isLatinWordChar(codePoints[i + right])) {
                     anchorOffset = right;
                     break;
                  }
               }
            }
         }
         keywordStarts[keywordCount] = i;
         keywordAnchors[keywordCount] = i + anchorOffset;
         keywordKinds[keywordCount] = kind;
         ++keywordCount;
         i += Math.max(1, length);
      }
      // Lines without a semantic keyword stay untouched: ordinary lyrics and instrumental text
      // should not get a stray ring or particles.
      if (keywordCount == 0) {
         return null;
      }
      int[] anchors = new int[keywordCount];
      int[] kinds = new int[keywordCount];
      System.arraycopy(keywordAnchors, 0, anchors, 0, keywordCount);
      System.arraycopy(keywordKinds, 0, kinds, 0, keywordCount);
      long[] starts = new long[keywordCount];
      KaraokeTimeline timeline = line.karaokeTimeline;
      long firstStart = Long.MAX_VALUE;
      long lastStart = Long.MIN_VALUE;
      for(int i = 0; i < keywordCount; ++i) {
         long startMs = this.resolveFocusKeywordStartMs(line, timeline, keywordStarts[i]);
         starts[i] = startMs;
         if (startMs < firstStart) firstStart = startMs;
         if (startMs > lastStart) lastStart = startMs;
      }
      // Stack one two-second unit per keyword: 2 keywords = 4s, 3 = 6s, and so on. If the
      // keywords are spread unusually far apart, extend just enough to cover the last one.
      long durationMs = FOCUS_EFFECT_UNIT_MS * keywordCount;
      if (lastStart >= firstStart) {
         durationMs = Math.max(durationMs, lastStart - firstStart + FOCUS_EFFECT_UNIT_MS);
      }
      int seed = (int)(line.timeMs * 31L) ^ (sourceIndex * 73856093) ^ (keywordStarts[0] * 19349663) ^ (keywordCount * 83492791);
      return new FocusSpec(anchors, starts, kinds, firstStart, durationMs, seed);
   }

   private long resolveFocusKeywordStartMs(@NonNull TimedLine line, @Nullable KaraokeTimeline timeline, int codePointIndex) {
      long startMs = line.timeMs;
      if (timeline != null) {
         int tokenCount = Math.min(timeline.tokenTimeMs.length, timeline.tokenStartCodePoint.length);
         for(int token = 0; token < tokenCount; ++token) {
            int tokenStart = timeline.tokenStartCodePoint[token];
            int tokenEnd = token < timeline.tokenEndCodePoint.length ? timeline.tokenEndCodePoint[token] : tokenStart + 1;
            if (codePointIndex >= tokenStart && codePointIndex < tokenEnd) {
               startMs = timeline.tokenTimeMs[token];
               break;
            }
         }
      }
      return Math.max(0L, startMs);
   }

   /**
    * Returns (effectKind << 8) | matchedCodePointLength at the given code point, choosing the
    * longest matching keyword. Latin keywords require word boundaries so "glove" does not fire
    * for "love"; Chinese and Japanese keywords match directly.
    */
   private int matchFocusKeyword(@NonNull int[] codePoints, int start) {
      int bestLength = 0;
      int bestKind = 0;
      int previous = start > 0 ? codePoints[start - 1] : 0;
      boolean previousIsLatinWord = isLatinWordChar(previous);
      for(int k = 0; k < FOCUS_KEYWORDS.length; ++k) {
         String keyword = FOCUS_KEYWORDS[k];
         int length = keyword.codePointCount(0, keyword.length());
         if (length <= bestLength || start + length > codePoints.length) {
            continue;
         }
         boolean latin = isAsciiLetter(keyword.codePointAt(0));
         if (latin && previousIsLatinWord) {
            continue;
         }
         boolean matches = true;
         int keywordOffset = 0;
         for(int j = 0; j < length; ++j) {
            int keywordCodePoint = keyword.codePointAt(keywordOffset);
            keywordOffset += Character.charCount(keywordCodePoint);
            if (Character.toLowerCase(keywordCodePoint) != Character.toLowerCase(codePoints[start + j])) {
               matches = false;
               break;
            }
         }
         if (!matches) {
            continue;
         }
         if (latin && start + length < codePoints.length && isLatinWordChar(codePoints[start + length])) {
            continue;
         }
         bestLength = length;
         bestKind = FOCUS_KEYWORD_KINDS[k];
      }
      return bestLength == 0 ? 0 : (bestKind << 8) | bestLength;
   }

   private static boolean isAsciiLetter(int cp) {
      return cp >= 'a' && cp <= 'z' || cp >= 'A' && cp <= 'Z';
   }

   private static boolean isLatinWordChar(int cp) {
      return isAsciiLetter(cp) || cp >= '0' && cp <= '9';
   }

   @Nullable
   private FocusAnchor resolveFocusAnchor(int sourceIndex, long renderPositionMs) {
      FocusSpec spec = this.resolveFocusSpec(sourceIndex);
      if (spec == null || sourceIndex < 0 || sourceIndex >= this.sourceGroups.size()) {
         return null;
      }
      long windowStart = spec.startMs - FOCUS_EFFECT_LEAD_MS;
      if (renderPositionMs < windowStart || renderPositionMs > spec.endMs) {
         return null;
      }
      int activeIndex = 0;
      for(int i = 0; i < spec.keywordCount; ++i) {
         if (renderPositionMs + FOCUS_EFFECT_LEAD_MS >= spec.keywordStartMs[i]) {
            activeIndex = i;
         }
      }
      int activeCodePoint = spec.anchorCodePointIndices[activeIndex];
      SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
      if (group.prepCountdown) {
         return null;
      }
      RowHolder targetHolder = null;
      int localCodePoint = -1;
      int firstRow = Math.max(0, group.firstMainRowIndex);
      int lastRow = Math.min(this.rowHolders.size() - 1, group.firstMainRowIndex + group.mainRowCount - 1);
      for(int rowIndex = firstRow; rowIndex <= lastRow; ++rowIndex) {
         RowHolder holder = (RowHolder)this.rowHolders.get(rowIndex);
         if (!holder.translation && !holder.prepCountdown && activeCodePoint >= holder.lineCodePointStart
               && activeCodePoint < holder.lineCodePointStart + holder.lineCodePointCount) {
            targetHolder = holder;
            localCodePoint = activeCodePoint - holder.lineCodePointStart;
            break;
         }
      }
      if (targetHolder == null) {
         return null;
      }
      CharRowFrame row = targetHolder.row;
      float alpha = row.getAlpha() * row.presentationAlpha;
      if (alpha <= 0.04F) {
         return null;
      }
      LyricGlyphRun focusRun = null;
      float localX = 0.0F;
      float localY = row.getHeight() * 0.5F;
      if (row.usingGlyphViews) {
         int count = Math.min(row.visibleGlyphCount, row.charViews.size());
         for(int i = 0; i < count; ++i) {
            if (localCodePoint >= row.glyphCodePointStart[i]
                  && localCodePoint < row.glyphCodePointStart[i] + row.glyphCodePointCount[i]) {
               focusRun = row.charViews.get(i);
               localX = (focusRun.getLeft() + focusRun.getRight()) * 0.5F;
               localY = (focusRun.getTop() + focusRun.getBottom()) * 0.5F
                     + focusRun.getTranslationY() + focusRun.getPresentationTranslationYPx();
               break;
            }
         }
      }
      if (focusRun == null) {
         if (localCodePoint < 0 || localCodePoint >= row.codePointLeftPx.length) {
            return null;
         }
         localX = row.rowTextView.getLeft() + row.codePointLeftPx[localCodePoint] + row.codePointAdvancePx[localCodePoint] * 0.5F
               + row.rowTextView.getEdgePaddingPx() * row.contentPresentationScale;
      }
      float cx = this.trackContainer.getLeft() + this.trackContainer.getTranslationX()
            + row.getLeft() + localX;
      float cy = this.trackContainer.getTop() + this.trackContainer.getTranslationY()
            + row.getTop() + row.layoutTranslationY + row.presentationOffsetY + localY;
      float sizePx = row.charTextPx * Math.max(1.0F, row.contentPresentationScale);
      // The ticker covers only the lyric rail; the particles belong on the full-screen blank
      // area to its right, so their centre is expressed in parent coordinates.
      float stageWidth = this.getWidth();
      float stageHeight = this.getHeight();
      if (this.getParent() instanceof View parent) {
         if (parent.getWidth() > 0) stageWidth = parent.getWidth();
         if (parent.getHeight() > 0) stageHeight = parent.getHeight();
      }
      float effectX = cx;
      float effectY = cy;
      float effectSpread = 1.0F;
      if (stageWidth > 0.0F && stageHeight > 0.0F) {
         float inset = Math.min(this.dpF(126.0F), Math.min(stageWidth, stageHeight) * 0.27F);
         effectX = stageWidth * 0.78F;
         effectY = stageHeight * 0.47F;
         effectX = Math.max(inset, Math.min(stageWidth - inset, effectX));
         effectY = Math.max(inset, Math.min(stageHeight - inset, effectY));
         float rightRoom = Math.max(this.dpF(38.0F), stageWidth - effectX - this.dpF(12.0F));
         effectSpread = Math.min(1.0F, rightRoom / this.dpF(132.0F));
      }
      return new FocusAnchor(spec, activeIndex, focusRun, cx, cy, effectX, effectY, effectSpread, sizePx, alpha);
   }

   private void resetFocusGlyphPulse() {
      if (this.pulsedFocusRun != null) {
         this.pulsedFocusRun.setFocusRotation(0.0F);
         this.pulsedFocusRun = null;
      }
   }

   private void clearFocusOverlay() {
      this.resetFocusGlyphPulse();
      if (this.focusOverlay != null && this.focusOverlayWasActive) {
         this.focusOverlay.postInvalidateOnAnimation(this.lastFocusDirtyLeft, this.lastFocusDirtyTop,
               this.lastFocusDirtyRight, this.lastFocusDirtyBottom);
      }
      this.focusOverlayWasActive = false;
   }

   private float focusOverlayHaloX(@NonNull FocusAnchor anchor) {
      return this.getLeft() + this.getTranslationX() + anchor.x * this.getScaleX();
   }

   private float focusOverlayHaloY(@NonNull FocusAnchor anchor) {
      return this.getTop() + this.getTranslationY() + anchor.y * this.getScaleY();
   }

   private float focusOverlaySize(@NonNull FocusAnchor anchor) {
      return anchor.sizePx * Math.max(this.getScaleX(), this.getScaleY());
   }

   /** Called from every timed frame and from layout/seek updates so the effect starts live. */
   private void invalidateFocusOverlay() {
      long renderPositionMs = this.resolveRenderPositionMs();
      FocusAnchor anchor = this.resolveFocusAnchor(this.resolveFocusSourceIndex(), renderPositionMs);
      LyricFocusOverlayView overlay = this.focusOverlay;
      if (anchor != null) {
         this.applyFocusGlyphPulse(anchor, renderPositionMs);
         if (overlay != null) {
            float haloX = this.focusOverlayHaloX(anchor);
            float haloY = this.focusOverlayHaloY(anchor);
            float size = this.focusOverlaySize(anchor);
            float haloRadius = size * 1.60F + this.dpF(10.0F);
            float effectRadius = this.dpF(180.0F);
            int left = (int)Math.floor(Math.min(haloX - haloRadius, anchor.effectX - effectRadius));
            int top = (int)Math.floor(Math.min(haloY - haloRadius, anchor.effectY - effectRadius));
            int right = (int)Math.ceil(Math.max(haloX + haloRadius, anchor.effectX + effectRadius));
            int bottom = (int)Math.ceil(Math.max(haloY + haloRadius, anchor.effectY + effectRadius));
            left = Math.max(0, left);
            top = Math.max(0, top);
            int stageWidth = overlay.getWidth() > 0 ? overlay.getWidth() : this.getWidth();
            int stageHeight = overlay.getHeight() > 0 ? overlay.getHeight() : this.getHeight();
            right = Math.min(stageWidth, right);
            bottom = Math.min(stageHeight, bottom);
            if (right > left && bottom > top) {
               this.lastFocusDirtyLeft = left;
               this.lastFocusDirtyTop = top;
               this.lastFocusDirtyRight = right;
               this.lastFocusDirtyBottom = bottom;
               this.focusOverlayWasActive = true;
               overlay.postInvalidateOnAnimation(left, top, right, bottom);
            }
         }
      } else {
         this.clearFocusOverlay();
      }
   }

   /** Draws the Monet-only focus halo and particle burst on the full-screen overlay canvas. */
   public void drawFocusOverlay(@NonNull Canvas canvas) {
      long renderPositionMs = this.resolveRenderPositionMs();
      FocusAnchor anchor = this.resolveFocusAnchor(this.resolveFocusSourceIndex(), renderPositionMs);
      if (anchor == null) {
         return;
      }
      float haloX = this.focusOverlayHaloX(anchor);
      float haloY = this.focusOverlayHaloY(anchor);
      float size = this.focusOverlaySize(anchor);
      int activeKind = anchor.spec.effectKinds[anchor.activeIndex];
      this.drawFocusHalo(canvas, anchor, renderPositionMs, haloX, haloY, size);
      this.drawFocusParticles(canvas, anchor, renderPositionMs, size);
      if (activeKind == FOCUS_EFFECT_HEART) {
         this.drawFocusRomanceText(canvas, anchor, renderPositionMs);
      }
   }

   private void drawFocusRomanceText(@NonNull Canvas canvas, @NonNull FocusAnchor anchor, long renderPositionMs) {
      long elapsed = renderPositionMs - anchor.spec.startMs;
      if (elapsed < -FOCUS_EFFECT_LEAD_MS || elapsed > anchor.spec.endMs - anchor.spec.startMs) {
         return;
      }
      long duration = anchor.spec.endMs - anchor.spec.startMs;
      float in = Math.min(1.0F, Math.max(0.0F, (elapsed + FOCUS_EFFECT_LEAD_MS) / 320.0F));
      float out = Math.min(1.0F, Math.max(0.0F, (duration - elapsed) / FOCUS_EFFECT_FADE_OUT_MS));
      float alpha = in * out * anchor.alpha;
      if (alpha <= 0.01F) {
         return;
      }
      float stageWidth = this.focusOverlay != null && this.focusOverlay.getWidth() > 0
            ? this.focusOverlay.getWidth() : this.getWidth();
      float stageHeight = this.focusOverlay != null && this.focusOverlay.getHeight() > 0
            ? this.focusOverlay.getHeight() : this.getHeight();
      String text = anchor.spec.romanceText;
      float baseSize = Math.max(this.dpF(22.0F), Math.min(this.dpF(34.0F), Math.min(stageWidth, stageHeight) * 0.048F));
      float maxWidth = Math.max(this.dpF(110.0F), Math.min(stageWidth * 0.30F, this.dpF(290.0F)));
      float baselineY = Math.min(stageHeight - this.dpF(30.0F), anchor.effectY + this.dpF(124.0F) + this.dpF(7.0F) * (1.0F - in));
      this.focusTextPaint.setTypeface(anchor.spec.romanceTypeface);
      this.focusTextPaint.setTextAlign(Paint.Align.CENTER);
      this.focusTextPaint.setLetterSpacing(anchor.spec.romanceLetterSpacing);
      this.focusTextPaint.setStyle(Paint.Style.FILL);
      this.focusTextPaint.setTextSize(baseSize);
      float measured = this.focusTextPaint.measureText(text);
      if (measured > maxWidth && measured > 0.0F) {
         this.focusTextPaint.setTextSize(Math.max(this.dpF(13.0F), baseSize * maxWidth / measured));
      }
      this.focusTextPaint.setColor(withAlpha(0xFFE0457B, 0.94F * alpha));
      canvas.drawText(text, anchor.effectX, baselineY, this.focusTextPaint);
   }

   private void applyFocusGlyphPulse(@Nullable FocusAnchor anchor, long renderPositionMs) {
      LyricGlyphRun run = anchor == null ? null : anchor.run;
      if (this.pulsedFocusRun != null && this.pulsedFocusRun != run) {
         this.pulsedFocusRun.setFocusRotation(0.0F);
         this.pulsedFocusRun = null;
      }
      if (anchor == null || run == null) {
         if (this.pulsedFocusRun != null) {
            this.pulsedFocusRun.setFocusRotation(0.0F);
            this.pulsedFocusRun = null;
         }
         return;
      }
      long elapsed = renderPositionMs - anchor.spec.keywordStartMs[anchor.activeIndex];
      float easeIn = Math.min(1.0F, Math.max(0.0F, (elapsed + FOCUS_EFFECT_LEAD_MS) / 220.0F));
      float easeOut = Math.min(1.0F, Math.max(0.0F, (FOCUS_EFFECT_UNIT_MS - elapsed) / 480.0F));
      // Every keyword occurrence gets its own gentle wiggle as it is sung; with two keywords
      // the rotation moves to the second character when its timestamp arrives.
      float rotation = 13.0F * (float)Math.sin(elapsed / 125.0D) * easeIn * easeOut;
      run.setFocusRotation(rotation);
      this.pulsedFocusRun = run;
   }

   private int focusEffectColor(int kind) {
      switch (kind) {
         case FOCUS_EFFECT_HEART: return 0xFFFF4D8D;
         case FOCUS_EFFECT_NOTE: return 0xFF5CB8FF;
         case FOCUS_EFFECT_DROP: return 0xFF63C7FF;
         case FOCUS_EFFECT_FIRE: return 0xFFFF7A45;
         default: return 0xFFFFD166;
      }
   }

   private int[] focusEffectPalette(int kind) {
      switch (kind) {
         case FOCUS_EFFECT_HEART: return FOCUS_HEART_COLORS;
         case FOCUS_EFFECT_NOTE: return FOCUS_NOTE_COLORS;
         case FOCUS_EFFECT_DROP: return FOCUS_DROP_COLORS;
         case FOCUS_EFFECT_FIRE: return FOCUS_FIRE_COLORS;
         default: return FOCUS_SPARKLE_COLORS;
      }
   }

   private static int withAlpha(int color, float alpha) {
      int a = Math.max(0, Math.min(255, Math.round(alpha * 255.0F)));
      return (color & 0x00FFFFFF) | (a << 24);
   }

   private void drawFocusHalo(@NonNull Canvas canvas, @NonNull FocusAnchor anchor, long renderPositionMs,
                              float centerX, float centerY, float sizePx) {
      int kind = anchor.spec.effectKinds[anchor.activeIndex];
      // Only the heart effect keeps its soft pink ring. Other keyword themes (sparkles, notes,
      // drops, fire) use rotation + particles only, so no stray yellow ring shows on ordinary text.
      if (kind != FOCUS_EFFECT_HEART) {
         return;
      }
      long elapsed = renderPositionMs - anchor.spec.keywordStartMs[anchor.activeIndex];
      if (elapsed < -FOCUS_EFFECT_LEAD_MS || elapsed > FOCUS_EFFECT_UNIT_MS) {
         return;
      }
      float in = Math.min(1.0F, Math.max(0.0F, (elapsed + FOCUS_EFFECT_LEAD_MS) / 280.0F));
      float out = Math.min(1.0F, Math.max(0.0F, (FOCUS_EFFECT_UNIT_MS - elapsed) / 520.0F));
      float visibility = in * out * anchor.alpha;
      if (visibility <= 0.01F) {
         return;
      }
      float pulse = 0.5F + 0.5F * (float)Math.sin(elapsed / 150.0D);
      int base = this.focusEffectColor(kind);
      float radius = sizePx * (0.92F + 0.10F * pulse);
      this.focusPaint.setStyle(Paint.Style.FILL);
      this.focusPaint.setColor(withAlpha(base, 0.07F * visibility));
      canvas.drawCircle(centerX, centerY, radius * 1.35F, this.focusPaint);
      this.focusPaint.setColor(withAlpha(base, 0.10F * visibility));
      canvas.drawCircle(centerX, centerY, radius * 1.05F, this.focusPaint);
      this.focusPaint.setStyle(Paint.Style.STROKE);
      this.focusPaint.setStrokeWidth(Math.max(1.2F, sizePx * 0.055F));
      this.focusPaint.setColor(withAlpha(base, 0.40F * visibility));
      canvas.drawCircle(centerX, centerY, radius, this.focusPaint);
      this.focusPaint.setStyle(Paint.Style.FILL);
   }

   private void drawFocusParticles(@NonNull Canvas canvas, @NonNull FocusAnchor anchor, long renderPositionMs, float focusSizePx) {
      long duration = anchor.spec.endMs - anchor.spec.startMs;
      long elapsed = renderPositionMs - anchor.spec.startMs;
      if (elapsed < -FOCUS_EFFECT_LEAD_MS || elapsed > duration) {
         return;
      }
      long windowElapsed = Math.max(0L, elapsed);
      float windowIn = Math.min(1.0F, Math.max(0.0F, (elapsed + FOCUS_EFFECT_LEAD_MS) / 220.0F));
      float windowOut = Math.min(1.0F, Math.max(0.0F, (duration - elapsed) / FOCUS_EFFECT_FADE_OUT_MS));
      float windowAlpha = windowIn * windowOut;
      if (windowAlpha <= 0.01F) {
         return;
      }
      int kind = anchor.spec.effectKinds[anchor.activeIndex];
      int[] palette = this.focusEffectPalette(kind);
      boolean heart = kind == FOCUS_EFFECT_HEART;
      int keywordCount = Math.max(1, anchor.spec.keywordCount);
      int total = Math.min(FOCUS_MAX_PARTICLES, (heart ? FOCUS_HEART_BASE_PARTICLES : FOCUS_BASE_PARTICLES) * keywordCount);
      int bigCount = Math.min(total, (heart ? FOCUS_HEART_BASE_BIG : FOCUS_BASE_BIG) * keywordCount);
      float density = this.getResources().getDisplayMetrics().density;
      float baseSize = Math.max(this.dpF(15.0F), focusSizePx * 1.12F);
      float centerX = anchor.effectX;
      float centerY = anchor.effectY;
      long emitWindowMs = Math.max(180L, duration - FOCUS_EFFECT_EMIT_TAIL_MS);
      long seedState = anchor.spec.seed;
      for(int i = 0; i < total; ++i) {
         seedState = seedState * 1664525L + 1013904223L;
         float r1 = ((seedState >>> 8) & 0xFFFFFF) / 16777216.0F;
         seedState = seedState * 1664525L + 1013904223L;
         float r2 = ((seedState >>> 8) & 0xFFFFFF) / 16777216.0F;
         seedState = seedState * 1664525L + 1013904223L;
         float r3 = ((seedState >>> 8) & 0xFFFFFF) / 16777216.0F;
         seedState = seedState * 1664525L + 1013904223L;
         float r4 = ((seedState >>> 8) & 0xFFFFFF) / 16777216.0F;
         seedState = seedState * 1664525L + 1013904223L;
         float r5 = ((seedState >>> 8) & 0xFFFFFF) / 16777216.0F;
         boolean big = i < bigCount;
         float sizeDp = big ? (heart ? 31.0F + r1 * 17.0F : 19.0F + r1 * 12.0F)
               : (heart ? 16.0F + r1 * 10.0F : 10.0F + r1 * 8.0F);
         float sizePx = sizeDp * density;
         long delayMs = (long)(r2 * emitWindowMs);
         long lifeMs = (long)(big ? 1250.0F + r3 * 650.0F : 1150.0F + r3 * 550.0F);
         float t = (windowElapsed - delayMs) / (float)lifeMs;
         if (t <= 0.0F || t >= 1.0F) {
            continue;
         }
         float ease = 1.0F - (1.0F - t) * (1.0F - t) * (1.0F - t);
         float fade = t < 0.14F ? t / 0.14F : (1.0F - t) / 0.86F;
         fade = fade * fade * (3.0F - 2.0F * fade);
         float alpha = fade * anchor.alpha * windowAlpha * (big ? 0.96F : 0.86F);
         if (alpha <= 0.01F) {
            continue;
         }
         float angle = (float)(i * 2.399963229728653D + r4 * 0.7D);
         float startRadius = baseSize * (big ? 0.72F : 0.55F) + r4 * this.dpF(8.0F);
         float travel = big ? this.dpF(48.0F) + r5 * this.dpF(66.0F) : this.dpF(30.0F) + r5 * this.dpF(52.0F);
         float radius = startRadius + travel * ease;
         float x = centerX + (float)Math.cos(angle) * radius * anchor.effectSpread
               + (float)Math.sin(t * 6.2831853F + r5 * 6.2831853F) * this.dpF(5.0F) * t;
         float y = centerY + (float)Math.sin(angle) * radius * 0.92F
               - this.dpF(12.0F + r2 * 18.0F) * t - this.dpF(6.0F) * t * t;
         float pop = 0.55F + 0.45F * (float)Math.sin(Math.min(1.0F, t * 1.35F) * Math.PI * 0.5F);
         float shrink = t > 0.72F ? 1.0F - (t - 0.72F) / 0.28F * 0.45F : 1.0F;
         float rotation = (r3 * 2.0F - 1.0F) * 22.0F + (float)Math.sin(t * 5.0F + r4 * 6.0F) * 8.0F;
         int color = palette[(int)(r1 * palette.length) % palette.length];
         this.focusPaint.setStyle(Paint.Style.FILL);
         this.focusPaint.setColor(withAlpha(color, alpha));
         int save = canvas.save();
         canvas.translate(x, y);
         canvas.rotate(rotation);
         this.drawFocusIcon(canvas, kind, sizePx * pop * shrink);
         canvas.restoreToCount(save);
      }
   }

   private void drawFocusIcon(@NonNull Canvas canvas, int kind, float size) {
      Path path = this.focusPath;
      path.reset();
      switch (kind) {
         case FOCUS_EFFECT_HEART:
            path.moveTo(0.0F, size * 0.38F);
            path.cubicTo(-size * 0.55F, size * 0.02F, -size * 0.95F, -size * 0.28F, -size * 0.55F, -size * 0.68F);
            path.cubicTo(-size * 0.28F, -size * 0.95F, 0.0F, -size * 0.65F, 0.0F, -size * 0.38F);
            path.cubicTo(0.0F, -size * 0.65F, size * 0.28F, -size * 0.95F, size * 0.55F, -size * 0.68F);
            path.cubicTo(size * 0.95F, -size * 0.28F, size * 0.55F, size * 0.02F, 0.0F, size * 0.38F);
            path.close();
            canvas.drawPath(path, this.focusPaint);
            break;
         case FOCUS_EFFECT_SPARKLE:
            this.buildStarPath(path, size * 0.62F, size * 0.17F, 4);
            canvas.drawPath(path, this.focusPaint);
            break;
         case FOCUS_EFFECT_NOTE:
            // Two-note beam.
            this.focusRect.set(-size * 0.34F, size * 0.10F, -size * 0.06F, size * 0.34F);
            path.addOval(this.focusRect, Path.Direction.CW);
            this.focusRect.set(size * 0.10F, -size * 0.02F, size * 0.38F, size * 0.22F);
            path.addOval(this.focusRect, Path.Direction.CW);
            path.addRect(-size * 0.18F, -size * 0.36F, -size * 0.06F, size * 0.24F, Path.Direction.CW);
            path.addRect(size * 0.26F, -size * 0.48F, size * 0.38F, size * 0.12F, Path.Direction.CW);
            path.addRect(-size * 0.18F, -size * 0.48F, size * 0.38F, -size * 0.34F, Path.Direction.CW);
            canvas.drawPath(path, this.focusPaint);
            break;
         case FOCUS_EFFECT_DROP:
            path.moveTo(0.0F, -size * 0.52F);
            path.cubicTo(size * 0.34F, -size * 0.10F, size * 0.46F, size * 0.18F, 0.0F, size * 0.48F);
            path.cubicTo(-size * 0.46F, size * 0.18F, -size * 0.34F, -size * 0.10F, 0.0F, -size * 0.52F);
            path.close();
            canvas.drawPath(path, this.focusPaint);
            break;
         case FOCUS_EFFECT_FIRE:
            path.moveTo(0.0F, -size * 0.55F);
            path.cubicTo(size * 0.12F, -size * 0.25F, size * 0.48F, -size * 0.05F, size * 0.30F, size * 0.38F);
            path.cubicTo(size * 0.20F, size * 0.55F, -size * 0.20F, size * 0.55F, -size * 0.30F, size * 0.38F);
            path.cubicTo(-size * 0.48F, size * 0.02F, -size * 0.22F, -size * 0.20F, -size * 0.12F, -size * 0.34F);
            path.cubicTo(-size * 0.06F, -size * 0.24F, 0.0F, -size * 0.42F, 0.0F, -size * 0.55F);
            path.close();
            canvas.drawPath(path, this.focusPaint);
            break;
         default:
            this.buildStarPath(path, size * 0.55F, size * 0.16F, 4);
            canvas.drawPath(path, this.focusPaint);
            break;
      }
   }

   private void buildStarPath(@NonNull Path path, float outer, float inner, int points) {
      for(int i = 0; i < points * 2; ++i) {
         double angle = -Math.PI / 2.0D + i * Math.PI / points;
         float radius = (i & 1) == 0 ? outer : inner;
         float x = (float)Math.cos(angle) * radius;
         float y = (float)Math.sin(angle) * radius;
         if (i == 0) {
            path.moveTo(x, y);
         } else {
            path.lineTo(x, y);
         }
      }
      path.close();
   }

   private static final class FocusSpec {
      final int[] anchorCodePointIndices;
      final long[] keywordStartMs;
      final int[] effectKinds;
      final int keywordCount;
      final long startMs;
      final long endMs;
      final int seed;
      final String romanceText;
      final Typeface romanceTypeface;
      final float romanceLetterSpacing;

      FocusSpec(int[] anchorCodePointIndices, long[] keywordStartMs, int[] effectKinds,
                long startMs, long durationMs, int seed) {
         this.anchorCodePointIndices = anchorCodePointIndices;
         this.keywordStartMs = keywordStartMs;
         this.effectKinds = effectKinds;
         this.keywordCount = anchorCodePointIndices.length;
         this.startMs = startMs;
         this.endMs = startMs + Math.max(FOCUS_EFFECT_UNIT_MS, durationMs);
         this.seed = seed;
         int phraseHash = seed ^ (seed >>> 16);
         int phraseIndex = Math.floorMod(phraseHash, FOCUS_ROMANCE_PHRASES.length);
         this.romanceText = FOCUS_ROMANCE_PHRASES[phraseIndex];
         int fontHash = seed * 1103515245 + 12345;
         int fontIndex = Math.floorMod(fontHash ^ (fontHash >>> 16), FOCUS_ROMANCE_TYPEFACES.length);
         this.romanceTypeface = FOCUS_ROMANCE_TYPEFACES[fontIndex];
         this.romanceLetterSpacing = 0.025F + (fontIndex % 3) * 0.015F;
      }
   }

   private static final class FocusAnchor {
      final FocusSpec spec;
      final int activeIndex;
      @Nullable
      final LyricGlyphRun run;
      final float x;
      final float y;
      final float effectX;
      final float effectY;
      final float effectSpread;
      final float sizePx;
      final float alpha;

      FocusAnchor(FocusSpec spec, int activeIndex, @Nullable LyricGlyphRun run, float x, float y, float effectX, float effectY, float effectSpread, float sizePx, float alpha) {
         this.spec = spec;
         this.activeIndex = activeIndex;
         this.run = run;
         this.x = x;
         this.y = y;
         this.effectX = effectX;
         this.effectY = effectY;
         this.effectSpread = effectSpread;
         this.sizePx = sizePx;
         this.alpha = alpha;
      }
   }

   private boolean shouldScheduleTimedLyricsFrame() {
      return this.tickerEnabled && this.playbackRunning && !this.progressScrubbingActive && this.isAttachedToWindow() && this.isShown() && this.getWindowVisibility() == 0 && this.getVisibility() == 0 && this.getAlpha() > 0.01F && !this.timedLines.isEmpty();
   }

   private void scheduleTimedLyricsFrameLoopIfNeeded() {
      if (!this.shouldScheduleTimedLyricsFrame()) {
         this.stopTimedLyricsFrameLoop();
      } else {
         long nowUptimeMs = SystemClock.uptimeMillis();
         long delayMs = this.resolveNextTimedLyricsFrameDelayMs(
               this.resolveRenderPositionMs(nowUptimeMs)
         );
         long dueUptimeMs = delayMs <= 0L ? nowUptimeMs : nowUptimeMs + delayMs;
         if (this.timedLyricsFrameLoopActive
               && this.timedLyricsFrameDueUptimeMs <= dueUptimeMs) {
            return;
         }

         if (this.timedLyricsFrameLoopActive) {
            this.removeCallbacks(this.timedLyricsFrameRunnable);
         }

         this.timedLyricsFrameLoopActive = true;
         this.timedLyricsFrameDueUptimeMs = dueUptimeMs;
         if (delayMs <= 0L) {
            // 直接挂 Choreographer 的帧回调，不再经 postOnAnimation 再转一次消息：120Hz 屏上
            // 就是每 8.3ms 一帧，60Hz 屏上每 16.7ms 一帧，动画永远跟满刷新率，不会被人为节流。
            if (!this.timedLyricsFrameCallbackQueued) {
               this.timedLyricsFrameCallbackQueued = true;
               android.view.Choreographer.getInstance().postFrameCallback(this.timedLyricsFrameCallback);
            }
         } else {
            this.postDelayed(this.timedLyricsFrameRunnable, delayMs);
         }
      }
   }

   private void stopTimedLyricsFrameLoop() {
      this.removeCallbacks(this.timedLyricsFrameRunnable);
      if (this.timedLyricsFrameCallbackQueued) {
         this.timedLyricsFrameCallbackQueued = false;
         android.view.Choreographer.getInstance().removeFrameCallback(this.timedLyricsFrameCallback);
      }
      this.timedLyricsFrameLoopActive = false;
      this.timedLyricsFrameDueUptimeMs = Long.MAX_VALUE;
      this.frameRenderPositionMs = Long.MIN_VALUE;
   }

   private long resolveNextTimedLyricsFrameDelayMs(long renderPositionMs) {
      if (this.shouldRunRealtimeTimedLyricsFrame(renderPositionMs)) {
         return 0L;
      }

      long nextBoundaryMs = this.resolveNextTimedLyricsVisualBoundaryMs(renderPositionMs);
      return LyricsFrameTimingPolicy.resolveWakeDelayMs(
            renderPositionMs,
            nextBoundaryMs,
            this.reportedPlaybackSpeed,
            TIMED_LYRICS_IDLE_WAKE_MS
      );
   }

   private long resolveNextTimedLyricsVisualBoundaryMs(long renderPositionMs) {
      long nextBoundaryMs = Long.MAX_VALUE;

      // Scan from the current visual state as well as future lines. A karaoke line can become the
      // active visual source during pre-scroll while its first-word timestamp is still in the
      // future, so starting at activeSourceIndex + 1 loses the boundary that starts its animation.
      int firstSourceIndex = Math.max(0, this.activeSourceIndex);
      if (this.activeSourceIndex < 0) {
         firstSourceIndex = 0;
      }

      FocusSpec activeFocusSpec = this.resolveFocusSpec(this.resolveFocusSourceIndex());
      if (activeFocusSpec != null) {
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               activeFocusSpec.startMs - FOCUS_EFFECT_LEAD_MS
         );
         // Wake once just after the effect window closes so the overlay is erased even when
         // there is no karaoke motion keeping the timed loop alive.
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               activeFocusSpec.endMs + 40L
         );
      }

      for(int i = firstSourceIndex; i < this.sourceGroups.size(); ++i) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               group.timeMs
         );

         if (!group.prepCountdown && i > 0) {
            SourceGroup previous = (SourceGroup)this.sourceGroups.get(i - 1);
            if (!previous.prepCountdown && previous.timeMs >= 0L && group.timeMs > previous.timeMs) {
               long scrollStartMs = group.timeMs - this.resolveKaraokeScrollAdvanceMs(i - 1, i);
               nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
                     renderPositionMs,
                     nextBoundaryMs,
                     scrollStartMs
               );
               if (!this.isKaraokeSource(i - 1)) {
                  long prepareAlphaStartMs = previous.timeMs
                        + (long)Math.round((float)(group.timeMs - previous.timeMs) * 0.5F);
                  nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
                        renderPositionMs,
                        nextBoundaryMs,
                        prepareAlphaStartMs
                  );
               }
            }
         }
      }

      for(int i = 0; i < this.sourceGroups.size(); ++i) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
         if (!group.prepCountdown || group.prepTargetTimeMs <= 0L) {
            continue;
         }

         long prepStartMs = this.resolvePrepCountdownStartMs(
               group.sourceIndex,
               group.prepTargetTimeMs
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               this.resolvePrepRevealStartMs(prepStartMs)
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               prepStartMs
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               group.prepTargetTimeMs
         );
      }

      for(int i = 0; i < this.timedNonLyricLines.size(); ++i) {
         TimedLine line = (TimedLine)this.timedNonLyricLines.get(i);
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               line.timeMs - NON_LYRIC_HINT_EARLY_MS
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               line.timeMs
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               line.timeMs + NON_LYRIC_HINT_SHOW_MS - NON_LYRIC_HINT_FADE_MS
         );
         nextBoundaryMs = LyricsFrameTimingPolicy.includeFutureBoundary(
               renderPositionMs,
               nextBoundaryMs,
               line.timeMs + NON_LYRIC_HINT_SHOW_MS
         );
      }

      return nextBoundaryMs;
   }

   private long resolveCurveSyncedScrollAdvanceMs() {
      float curveInput = this.resolveInterpolatorInputForOutput(this.trackScrollInterpolator, KARAOKE_SCROLL_SYNC_VISUAL_PROGRESS);
      return Math.max(1L, (long)Math.round((float)TRACK_SCROLL_ANIM_MS * curveInput));
   }

   private float resolveInterpolatorInputForOutput(@NonNull Interpolator interpolator, float targetOutput) {
      float target = this.clampAlpha(targetOutput);
      float low = 0.0F;
      float high = 1.0F;

      for(int i = 0; i < KARAOKE_SCROLL_SYNC_SEARCH_STEPS; ++i) {
         float mid = (low + high) * 0.5F;
         float value = this.clampAlpha(interpolator.getInterpolation(mid));
         if (value < target) {
            low = mid;
         } else {
            high = mid;
         }
      }

      return high;
   }

   private boolean shouldRunRealtimeTimedLyricsFrame(long renderPositionMs) {
      if (!this.sourceAlphaTransitionActive && this.trackAnimator == null && this.preScrollAnimator == null && this.activeLagSession == null) {
         if (this.hasActiveKaraokeMotionFrame(renderPositionMs) || this.hasRecentKaraokeGlyphLiftFrame(renderPositionMs)
               || this.hasActiveFocusEffectFrame(renderPositionMs)) {
            return true;
         } else {
            return this.hasCollapsedKaraokeHandoffFrame(renderPositionMs)
                  || this.hasFinishingKaraokeHandoffFrame(renderPositionMs)
                  || this.hasActivePrepRevealFrame(renderPositionMs)
                  || this.hasActivePrepCountdownFrame(renderPositionMs)
                  || this.hasActiveNonLyricHintFadeFrame(renderPositionMs)
                  || this.isPreparedNextAlphaWindowActive(renderPositionMs);
         }
      } else {
         return true;
      }
   }

   private boolean hasRecentKaraokeGlyphLiftFrame(long renderPositionMs) {
      if (this.activeSourceIndex < 0 || this.sourceGroups.isEmpty()) {
         return false;
      }

      int lastSourceIndex = Math.min(this.activeSourceIndex, this.sourceGroups.size() - 1);
      int firstSourceIndex = Math.max(0, lastSourceIndex - KARAOKE_GLYPH_LIFT_TRAILING_SOURCE_WINDOW);
      for(int sourceIndex = lastSourceIndex; sourceIndex >= firstSourceIndex; --sourceIndex) {
         if (this.hasSourceKaraokeGlyphLiftFrame(sourceIndex, renderPositionMs)) {
            return true;
         }
      }

      return false;
   }

   private boolean hasSourceKaraokeGlyphLiftFrame(int sourceIndex, long renderPositionMs) {
      if (sourceIndex < 0 || sourceIndex >= this.sourceGroups.size()) {
         return false;
      }

      SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
      int firstRowIndex = Math.max(0, group.firstRowIndex);
      int lastRowIndex = Math.min(this.rowHolders.size() - 1, group.lastRowIndex);
      for(int rowIndex = firstRowIndex; rowIndex <= lastRowIndex; ++rowIndex) {
         RowHolder holder = (RowHolder)this.rowHolders.get(rowIndex);
         if (holder.sourceIndex == sourceIndex && holder.row.hasInFlightKaraokeGlyphLift(renderPositionMs)) {
            return true;
         }
      }

      return false;
   }

   private boolean hasActiveKaraokeMotionFrame(long renderPositionMs) {
      if (this.activeSourceIndex >= 0 && this.activeSourceIndex < this.timedLines.size() && this.activeSourceIndex < this.sourceGroups.size()) {
         TimedLine activeLine = (TimedLine)this.timedLines.get(this.activeSourceIndex);
         KaraokeTimeline mainTimeline = activeLine.karaokeTimeline;
         KaraokeTimeline translationTimeline = this.activeSourceIndex < this.timedTranslationTimelines.size() ? (KaraokeTimeline)this.timedTranslationTimelines.get(this.activeSourceIndex) : null;
         long motionEndMs = Math.max(this.resolveKaraokeTimelineMotionEndMs(mainTimeline), this.resolveKaraokeTimelineMotionEndMs(translationTimeline));
         if (motionEndMs == Long.MIN_VALUE) {
            return false;
         } else {
            long motionStartMs = Math.max(0L, ((SourceGroup)this.sourceGroups.get(this.activeSourceIndex)).timeMs);
            return renderPositionMs >= motionStartMs && renderPositionMs < motionEndMs;
         }
      } else {
         return false;
      }
   }

   private boolean hasFinishingKaraokeHandoffFrame(long renderPositionMs) {
      return this.resolveFinishingKaraokeSourceIndex(renderPositionMs) >= 0;
   }

   private boolean hasCollapsedKaraokeHandoffFrame(long renderPositionMs) {
      return this.resolveCollapsedKaraokeSpan(renderPositionMs) != null;
   }

   private int resolveFinishingKaraokeSourceIndex(long renderPositionMs) {
      if (this.activeSourceIndex <= 0 || this.activeSourceIndex >= this.sourceGroups.size()) {
         return -1;
      }
      // A held long note can legitimately finish after the next line's timestamp. Keep
      // feeding the previous row until its own token duration has actually completed, so the
      // final characters never freeze half-coloured when the active line rolls over.
      int firstTrailing = Math.max(0, this.activeSourceIndex - KARAOKE_GLYPH_LIFT_TRAILING_SOURCE_WINDOW);
      for(int sourceIndex = this.activeSourceIndex - 1; sourceIndex >= firstTrailing; --sourceIndex) {
         if (this.isKaraokeSource(sourceIndex)
               && this.resolveKaraokeSourceMotionEndMs(sourceIndex) > renderPositionMs) {
            return sourceIndex;
         }
      }
      return -1;
   }

   private void clampTerminalEnd(@Nullable KaraokeTimeline timeline, long nextStartMs) {
      if (timeline != null && timeline.terminalEndMs > 0L && timeline.terminalEndMs >= nextStartMs) {
         int count = timeline.tokenTimeMs.length;
         long lastStartMs = count > 0 ? timeline.tokenTimeMs[count - 1] : Long.MAX_VALUE;
         // Past the next start it would hold this line over the next one: cut, or drop it.
         timeline.terminalEndMs = nextStartMs - 1L > lastStartMs ? nextStartMs - 1L : -1L;
      }
   }

   private long resolveKaraokeTimelineMotionEndMs(@Nullable KaraokeTimeline timeline) {
      if (timeline == null) {
         return Long.MIN_VALUE;
      } else {
         int tokenCount = Math.min(timeline.tokenTimeMs.length, timeline.tokenEndCodePoint.length);
         if (tokenCount <= 0) {
            return Long.MIN_VALUE;
         } else {
            long lastTokenStartMs = timeline.tokenTimeMs[tokenCount - 1];
            if (lastTokenStartMs < 0L) {
               return Long.MIN_VALUE;
            } else {
               return lastTokenStartMs + this.resolveKaraokeTokenDurationMs(timeline, tokenCount - 1, tokenCount);
            }
         }
      }
   }

   private long resolveKaraokeTokenDurationMs(@NonNull KaraokeTimeline timeline, int tokenIndex, int tokenCount) {
      long tokenStartMs = timeline.tokenTimeMs[tokenIndex];
      if (timeline.tokenEndTimeMs != null && tokenIndex < timeline.tokenEndTimeMs.length) {
         long explicitEndMs = timeline.tokenEndTimeMs[tokenIndex];
         if (explicitEndMs > tokenStartMs) {
            long durationMs = explicitEndMs - tokenStartMs;
            if (tokenIndex + 1 < tokenCount) {
               long nextStartMs = timeline.tokenTimeMs[tokenIndex + 1];
               if (nextStartMs > tokenStartMs) {
                  durationMs = Math.min(durationMs, nextStartMs - tokenStartMs);
               }
            }
            return Math.max(1L, durationMs);
         }
      }

      if (tokenIndex + 1 < tokenCount) {
         long nextStartMs = timeline.tokenTimeMs[tokenIndex + 1];
         if (nextStartMs > tokenStartMs) {
            return nextStartMs - tokenStartMs;
         }
      } else if (timeline.terminalEndMs > tokenStartMs) {
         return timeline.terminalEndMs - tokenStartMs;
      }

      if (tokenIndex > 0) {
         long previousStartMs = timeline.tokenTimeMs[tokenIndex - 1];
         if (tokenStartMs > previousStartMs) {
            return tokenStartMs - previousStartMs;
         }
      }

      // No explicit word end, no next word and no terminal end: scale the fallback with this
      // line's own glyph pace instead of a fixed 360 ms tail. Slow ballads and fast rap lines
      // then finish their last syllable at different, data-derived speeds.
      int visibleGlyphs = tokenIndex < timeline.tokenVisibleCodePointCount.length
            ? timeline.tokenVisibleCodePointCount[tokenIndex] : 0;
      long estimatedMs = timeline.averageGlyphIntervalMs * Math.max(1, visibleGlyphs);
      return Math.max(60L, Math.min(2000L, estimatedMs));
   }

   private boolean hasActivePrepCountdownFrame(long renderPositionMs) {
      if (this.introPrepEligible && !this.rowHolders.isEmpty() && this.visualSourceIndex >= 0) {
         for(int i = 0; i < this.rowHolders.size(); ++i) {
            RowHolder holder = (RowHolder)this.rowHolders.get(i);
            if (holder.prepCountdown && !holder.translation && holder.sourceIndex == this.visualSourceIndex) {
               long startMs = this.resolvePrepCountdownStartMs(holder.sourceIndex, holder.prepTargetTimeMs);
               if (this.resolvePrepCountdownProgress(startMs, holder.prepTargetTimeMs, renderPositionMs) >= 0.0F) {
                  return true;
               }
            }
         }

         return false;
      } else {
         return false;
      }
   }

   private boolean hasActivePrepRevealFrame(long renderPositionMs) {
      if (!this.introPrepEligible || this.sourceGroups.isEmpty()) {
         return false;
      } else {
         for(int i = 0; i < this.sourceGroups.size(); ++i) {
            SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
            if (group.prepCountdown && group.prepTargetTimeMs > 0L) {
               long prepStartMs = this.resolvePrepCountdownStartMs(
                     group.sourceIndex,
                     group.prepTargetTimeMs
               );
               long revealStartMs = this.resolvePrepRevealStartMs(prepStartMs);
               if (LyricsFrameTimingPolicy.isActiveInterval(
                     renderPositionMs,
                     revealStartMs,
                     prepStartMs
               )) {
                  return true;
               }
            }
         }

         return false;
      }
   }

   private boolean hasActiveNonLyricHintFadeFrame(long renderPositionMs) {
      for(int i = 0; i < this.timedNonLyricLines.size(); ++i) {
         long lineTimeMs = ((TimedLine)this.timedNonLyricLines.get(i)).timeMs;
         if (LyricsFrameTimingPolicy.isActiveInterval(
               renderPositionMs,
               lineTimeMs - NON_LYRIC_HINT_EARLY_MS,
               lineTimeMs
         ) || LyricsFrameTimingPolicy.isActiveInterval(
               renderPositionMs,
               lineTimeMs + NON_LYRIC_HINT_SHOW_MS - NON_LYRIC_HINT_FADE_MS,
               lineTimeMs + NON_LYRIC_HINT_SHOW_MS
         )) {
            return true;
         }
      }

      return false;
   }

   private boolean isPreparedNextAlphaWindowActive(long renderPositionMs) {
      return false;
   }

   private void beginManualScrollPause() {
      this.cancelScheduledManualScrollResume();
      this.stopManualScrollFling();
      this.manualScrollActive = true;
      this.syncPassedReveal();
      if (!this.manualScrollNoBlur) {
         this.manualScrollNoBlur = true;
         this.refreshRowColors();
         this.refreshRowBlurState();
      }

      if (this.browseHandoffAnimator == null && this.sourceAlphaTransitionActive && this.trackAnimator != null && this.trackAnimator.isRunning()) {
         // Grabbed mid line change: the track stops here, the highlight finishes its handover.
         int targetSource = this.sourceAlphaTransitionTo;
         float progress = this.sourceAlphaTransitionProgress;
         this.stopTrackAnimatorForVisualHandoff();
         this.resetTrackScrollMotionSample();
         this.runBrowseHandoffAnimator(targetSource, progress);
      } else {
         this.stopTrackAnimator();
      }

      this.clearRowLagAnimations();
      this.applyFocusDrivenGeometry(true, this.resolveSettledSourceIndex(), true);
      this.scheduleTimedLyricsFrameLoopIfNeeded();
   }

   /**
    * The sung line changes while the lyrics are browsed: its highlight hands over the way it does
    * on a line change (same duration and curve), only the track stays where the user left it.
    */
   private void startBrowseHandoff(int targetSource, long renderPositionMs, boolean immediate) {
      this.finishBrowseHandoff();
      int fromSource = this.visualSourceIndex;
      boolean animate = !immediate && fromSource >= 0 && targetSource >= 0 && this.isAttachedToWindow() && this.getVisibility() == VISIBLE && this.getAlpha() > 0.01F;
      if (!animate) {
         this.clearSourceAlphaTransition();
         this.commitVisualSourceIndex(targetSource);
         return;
      }

      float outgoingStartAlpha = this.resolveCurrentDisplayedMainRowAlpha(fromSource, renderPositionMs);
      float incomingStartAlpha = this.resolveSourceTransitionIncomingStartAlpha(targetSource, renderPositionMs);
      this.beginSourceAlphaTransition(fromSource, targetSource, outgoingStartAlpha, incomingStartAlpha);
      this.runBrowseHandoffAnimator(targetSource, 0.0F);
   }

   private void runBrowseHandoffAnimator(final int targetSource, float startProgress) {
      final float start = this.clampAlpha(startProgress);
      final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(0.0F, 1.0F);
      this.browseHandoffAnimator = animator;
      this.browseHandoffTargetSource = targetSource;
      animator.setDuration(Math.max(1L, Math.round((double)TRACK_SCROLL_ANIM_MS * (1.0 - start))));
      animator.setInterpolator(this.trackScrollInterpolator);
      animator.addUpdateListener((a) -> {
         if (this.browseHandoffAnimator != animator) return;
         this.updateSourceAlphaTransitionProgress(start + (1.0F - start) * a.getAnimatedFraction());
         long renderPositionMs = this.resolveRenderPositionMs();
         this.refreshRowAlphaState(renderPositionMs);
         this.refreshPrepCountdownRows(renderPositionMs);
      });
      animator.addListener(new AnimatorListenerAdapter() {
         public void onAnimationEnd(Animator animation) {
            if (NowPlayingLyricsTickerView.this.browseHandoffAnimator == animator) {
               NowPlayingLyricsTickerView.this.browseHandoffAnimator = null;
               NowPlayingLyricsTickerView.this.completeBrowseHandoff(targetSource);
            }
         }
      });
      animator.start();
   }

   /** Ends a running browse handover at once, the new line fully highlighted. */
   private void finishBrowseHandoff() {
      ValueAnimator animator = this.browseHandoffAnimator;
      if (animator == null) return;
      this.browseHandoffAnimator = null;
      animator.cancel();
      this.completeBrowseHandoff(this.browseHandoffTargetSource);
   }

   /** Stops driving a browse handover but leaves it where it is, for the track animator to carry on. */
   private void detachBrowseHandoff() {
      ValueAnimator animator = this.browseHandoffAnimator;
      if (animator == null) return;
      this.browseHandoffAnimator = null;
      animator.cancel();
   }

   private void completeBrowseHandoff(int targetSource) {
      this.updateSourceAlphaTransitionProgress(1.0F);
      this.commitVisualSourceIndex(targetSource);
      this.clearSourceAlphaTransition();
      long renderPositionMs = this.resolveRenderPositionMs();
      this.refreshRowAlphaState(renderPositionMs);
      this.refreshPrepCountdownRows(renderPositionMs);
   }

   /** The line at the middle of the view (or the first one below it). */
   private int resolveBrowseAnchorSourceIndex() {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      if (innerHeight <= 0) return -1;
      float trackY = (float)innerHeight * 0.5F - this.trackContainer.getTranslationY();
      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         if ((float)holder.bottom >= trackY) {
            return holder.sourceIndex;
         }
      }

      return -1;
   }

   private void scheduleManualScrollResume() {
      if (!this.manualScrollActive || this.manualTouchDown || this.manualScrollDragging || this.manualScrollFlinging || !this.tickerEnabled || !this.playbackRunning || this.progressScrubbingActive || !this.isAttachedToWindow()) {
         return;
      }

      if (!this.manualScrollResumePending) {
         this.manualScrollResumePending = true;
         this.postDelayed(this.manualScrollResumeRunnable, MANUAL_SCROLL_RESUME_DELAY_MS);
      }
   }

   private void cancelScheduledManualScrollResume() {
      this.removeCallbacks(this.manualScrollResumeRunnable);
      this.manualScrollResumePending = false;
   }

   private void finishManualScrollPause() {
      this.cancelScheduledManualScrollResume();
      if (!this.tickerEnabled || !this.playbackRunning || this.progressScrubbingActive) {
         this.manualScrollDragging = false;
         this.updateManualPressedSourceIndex(-1, true);
         return;
      }

      if (this.manualScrollActive || this.manualScrollNoBlur) {
         this.manualScrollActive = false;
         this.syncPassedReveal();
         this.manualScrollDragging = false;
         this.updateManualPressedSourceIndex(-1, true);
         this.manualScrollNoBlur = false;
         this.refreshRowColors();
         long renderPositionMs = this.resolveRenderPositionMs();
         int targetSource = this.resolveCurrentSourceIndex(renderPositionMs);
         boolean carryHandoff = this.browseHandoffAnimator != null && this.sourceAlphaTransitionActive && targetSource >= 0 && this.browseHandoffTargetSource == targetSource && this.sourceAlphaTransitionTo == targetSource;
         if (carryHandoff) {
            this.detachBrowseHandoff();
         } else {
            this.finishBrowseHandoff();
         }

         if (targetSource >= 0) {
            this.activeSourceIndex = targetSource;
            if (!carryHandoff) {
               this.clearSourceAlphaTransition();
            }
            this.clearRowLagAnimations();
            float startY = this.trackContainer.getTranslationY();
            float targetY = this.resolveTrackTranslationY(targetSource);
            this.startTrackAnimatorTo(startY, targetY, (LagSession)null, targetSource);
         } else {
            this.resolveAndApplyActiveSource(false);
         }

         this.scheduleTimedLyricsFrameLoopIfNeeded();
      }
   }

   private void refreshPrepCountdownRows(long renderPositionMs) {
      this.refreshNonLyricHint(renderPositionMs);
      if (!this.rowHolders.isEmpty()) {
         boolean needsFrame = false;
         boolean stabilizeVisualProgress = this.shouldStabilizeTimedVisualProgress();

         for(int i = 0; i < this.rowHolders.size(); ++i) {
            RowHolder holder = (RowHolder)this.rowHolders.get(i);
            if (holder.prepCountdown && !holder.translation) {
               if (holder.sourceIndex != this.visualSourceIndex) {
                  holder.row.applyPrepDotsProgress(-1.0F, -1.0F, 0.0F, false);
               } else {
                     long startMs = this.resolvePrepCountdownStartMs(holder.sourceIndex, holder.prepTargetTimeMs);
                     if (startMs < 0L) {
                        holder.row.applyPrepDotsProgress(-1.0F, -1.0F, 0.0F, false);
                     } else {
                        float progress = this.resolvePrepCountdownProgress(startMs, holder.prepTargetTimeMs, renderPositionMs);
                        if (progress < 0.0F) {
                           if (renderPositionMs >= holder.prepTargetTimeMs) {
                              holder.row.applyPrepDotsProgress(1.0F, 1.0F, 1.0F, false);
                           } else {
                              holder.row.applyPrepDotsProgress(-1.0F, -1.0F, 0.0F, false);
                           }
                        } else {
                           long totalDurationMs = Math.max(1L, holder.prepTargetTimeMs - startMs);
                           long finalWindowMs = Math.min(1600L, Math.max(900L, totalDurationMs / 3L));
                           long finalWindowStartMs = holder.prepTargetTimeMs - finalWindowMs;
                           float finalProgress = renderPositionMs >= finalWindowStartMs ? this.clampAlpha((float)(renderPositionMs - finalWindowStartMs) / (float)Math.max(1L, finalWindowMs)) : -1.0F;
                           float finalStageStartProgress = this.clampAlpha((float)(totalDurationMs - finalWindowMs) / (float)totalDurationMs);
                           float sequenceProgress;
                           if (finalProgress >= 0.0F) {
                              sequenceProgress = 1.0F;
                           } else if (finalStageStartProgress <= 0.001F) {
                              sequenceProgress = 1.0F;
                           } else {
                              sequenceProgress = this.clampAlpha(progress / finalStageStartProgress);
                           }

                           holder.row.applyPrepDotsProgress(progress, finalProgress, sequenceProgress, stabilizeVisualProgress);
                           if (renderPositionMs < holder.prepTargetTimeMs) {
                              needsFrame = true;
                           }
                        }
                  }
               }
            }
         }

         if (needsFrame) {
            if (!this.timedLyricsFrameDispatching) {
               this.scheduleTimedLyricsFrameLoopIfNeeded();
               this.postInvalidateOnAnimation();
            }
         }

      }
   }

   public boolean onTouchEvent(MotionEvent event) {
      if (!this.shouldHandleLyricsTouch()) {
         return super.onTouchEvent(event);
      } else {
         this.trackManualVelocity(event);
         switch (event.getActionMasked()) {
            case 0:
               this.manualTouchDown = true;
               this.manualTouchCaughtFling = this.manualScrollFlinging;
               this.manualTouchMovedBeyondSlop = false;
               this.stopManualScrollFling();
               this.cancelScheduledManualScrollResume();
               this.manualDownX = event.getX();
               this.manualDownY = event.getY();
               this.manualLastY = this.manualDownY;
               this.manualDownTrackY = this.trackContainer.getTranslationY();
               this.manualScrollDragging = false;
               this.updateManualPressedSourceIndex(this.manualTouchCaughtFling ? -1 : this.resolveSourceIndexAtLocalY(event.getY()), true);
               if (this.getParent() != null) {
                  this.getParent().requestDisallowInterceptTouchEvent(true);
               }

               return true;
            case 1:
               this.manualTouchDown = false;
               if (this.getParent() != null) {
                  this.getParent().requestDisallowInterceptTouchEvent(false);
               }

               boolean click = !this.manualScrollDragging && !this.manualTouchMovedBeyondSlop && !this.manualTouchCaughtFling && Math.abs(event.getX() - this.manualDownX) <= this.clickMoveCancelPx && Math.abs(event.getY() - this.manualDownY) <= this.clickMoveCancelPx && Math.abs(this.trackContainer.getTranslationY() - this.manualDownTrackY) < 0.5F;
               if (click) {
                  this.recycleManualVelocityTracker();
                  this.updateManualPressedSourceIndex(-1, true);
                  this.finishManualClickTouch();
                  this.performClick();
                  this.dispatchLyricLineClick(event.getY());
                  return true;
               }

               this.updateManualPressedSourceIndex(-1, true);
               float velocityY = this.resolveManualScrollVelocityY();
               this.recycleManualVelocityTracker();
               this.manualScrollDragging = false;
               if (!this.startManualScrollFlingOrSpringBack(velocityY)) {
                  this.scheduleManualScrollResume();
               }
               return true;
            case 2:
               float y = event.getY();
               float dyFromDown = y - this.manualDownY;
               float dxFromDown = event.getX() - this.manualDownX;
               if (!this.manualTouchMovedBeyondSlop && Math.hypot((double)dxFromDown, (double)dyFromDown) > (double)this.clickMoveCancelPx) {
                  this.manualTouchMovedBeyondSlop = true;
                  this.updateManualPressedSourceIndex(-1, true);
               }
               boolean dragStarted = false;
               if (!this.manualScrollDragging && Math.abs(dyFromDown) > (float)this.touchSlopPx && Math.abs(dyFromDown) >= Math.abs(dxFromDown) * 0.75F) {
                  this.manualScrollDragging = true;
                  dragStarted = true;
                  this.updateManualPressedSourceIndex(-1, true);
                  this.beginManualScrollPause();
                  this.manualLastY = y;
               } else if (!this.manualScrollDragging && !this.manualTouchMovedBeyondSlop && !this.manualTouchCaughtFling) {
                  this.updateManualPressedSourceIndex(this.resolveSourceIndexAtLocalY(y), true);
               }

               if (this.manualScrollDragging) {
                  float dy = dragStarted ? dyFromDown - Math.signum(dyFromDown) * (float)this.touchSlopPx : y - this.manualLastY;
                  this.manualLastY = y;
                  if (Math.abs(dy) > 1.0E-4F) {
                     this.trackContainer.setTranslationY(this.applyManualDragTranslationY(this.trackContainer.getTranslationY(), dy));
                     this.refreshRowEdgeFadeState();
                     this.invalidate();
                  }
               }

               return true;
            case 3:
               this.manualTouchDown = false;
               if (this.getParent() != null) {
                  this.getParent().requestDisallowInterceptTouchEvent(false);
               }

               this.updateManualPressedSourceIndex(-1, true);
               this.recycleManualVelocityTracker();
               this.manualScrollDragging = false;
               if (!this.startManualScrollFlingOrSpringBack(0.0F)) {
                  this.scheduleManualScrollResume();
               }
               return true;
            default:
               return true;
         }
      }
   }

   /**
    * A mouse wheel (or a touchpad scrolling as one) browses the lyrics as a drag does: the
    * ticker pauses on the first notch and goes back to the playing line after the same delay.
    */
   @Override
   public boolean onGenericMotionEvent(MotionEvent event) {
      if (event.getActionMasked() == MotionEvent.ACTION_SCROLL
            && event.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)
            && this.shouldHandleLyricsTouch()) {
         float notches = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
         if (Math.abs(notches) > 1.0E-4F) {
            this.stopManualScrollFling();
            this.cancelScheduledManualScrollResume();
            if (!this.manualScrollActive) this.beginManualScrollPause();
            float step = ViewConfiguration.get(this.getContext()).getScaledVerticalScrollFactor();
            // Wheel up shows earlier lines: the track moves down.
            this.trackContainer.setTranslationY(this.clampTrackTranslationY(
                  this.trackContainer.getTranslationY() + notches * step));
            this.refreshRowEdgeFadeState();
            this.invalidate();
            this.scheduleManualScrollResume();
            return true;
         }
      }
      return super.onGenericMotionEvent(event);
   }

   private void trackManualVelocity(@NonNull MotionEvent event) {
      if (event.getActionMasked() == 0) {
         this.recycleManualVelocityTracker();
         this.manualVelocityTracker = VelocityTracker.obtain();
      }

      if (this.manualVelocityTracker != null) {
         this.manualVelocityTracker.addMovement(event);
      }
   }

   private float resolveManualScrollVelocityY() {
      if (this.manualVelocityTracker == null) {
         return 0.0F;
      } else {
         try {
            this.manualVelocityTracker.computeCurrentVelocity(1000, (float)this.maxFlingVelocityPx);
            return this.manualVelocityTracker.getYVelocity();
         } catch (Throwable var2) {
            return 0.0F;
         }
      }
   }

   private void recycleManualVelocityTracker() {
      if (this.manualVelocityTracker != null) {
         try {
            this.manualVelocityTracker.recycle();
         } catch (Throwable var2) {
         }

         this.manualVelocityTracker = null;
      }
   }

   private float applyManualDragTranslationY(float currentY, float dy) {
      float minY = this.resolveMinTrackTranslationY();
      float maxY = this.resolveMaxTrackTranslationY();
      if (minY > maxY) {
         float tmp = minY;
         minY = maxY;
         maxY = tmp;
      }
      boolean overscrolled = (currentY < minY && dy < 0.0F) || (currentY > maxY && dy > 0.0F);
      float next = currentY + (overscrolled ? dy * 0.35F : dy);
      float maxOver = this.dpF(72.0F);
      return Math.max(minY - maxOver, Math.min(maxY + maxOver, next));
   }

   private boolean startManualScrollFlingOrSpringBack(float velocityY) {
      int startY = Math.round(this.trackContainer.getTranslationY());
      int minY = Math.round(this.resolveMinTrackTranslationY());
      int maxY = Math.round(this.resolveMaxTrackTranslationY());
      if (minY > maxY) {
         int tmp = minY;
         minY = maxY;
         maxY = tmp;
      }
      if (startY < minY || startY > maxY) {
         this.cancelScheduledManualScrollResume();
         this.manualScrollFlinging = true;
         this.manualScrollScroller.springBack(0, startY, 0, 0, minY, maxY);
         this.postOnAnimation(this.manualScrollFlingRunnable);
         return true;
      }
      return this.startManualScrollFling(velocityY);
   }

   private boolean startManualScrollFling(float velocityY) {
      if (!this.manualScrollActive || Math.abs(velocityY) < (float)this.minFlingVelocityPx) {
         return false;
      } else {
         int startY = Math.round(this.trackContainer.getTranslationY());
         int minY = Math.round(this.resolveMinTrackTranslationY());
         int maxY = Math.round(this.resolveMaxTrackTranslationY());
         if (minY > maxY) {
            int tmp = minY;
            minY = maxY;
            maxY = tmp;
         }

         if (minY == maxY) {
            return false;
         } else {
            this.cancelScheduledManualScrollResume();
            this.manualScrollFlinging = true;
            this.manualScrollScroller.fling(0, startY, 0, Math.round(velocityY), 0, 0, minY, maxY);
            this.postOnAnimation(this.manualScrollFlingRunnable);
            return true;
         }
      }
   }

   private void runManualScrollFlingFrame() {
      if (!this.manualScrollFlinging) {
         return;
      }

      if (this.manualScrollScroller.computeScrollOffset()) {
         this.trackContainer.setTranslationY((float)this.manualScrollScroller.getCurrY());
         this.refreshRowEdgeFadeState();
         this.invalidate();
         this.postOnAnimation(this.manualScrollFlingRunnable);
      } else {
         this.manualScrollFlinging = false;
         this.scheduleManualScrollResume();
      }
   }

   private void stopManualScrollFling() {
      this.removeCallbacks(this.manualScrollFlingRunnable);
      if (!this.manualScrollScroller.isFinished()) {
         this.manualScrollScroller.abortAnimation();
      }

      this.manualScrollFlinging = false;
   }

   private float resolveMinTrackTranslationY() {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      float contentHeight = (float)Math.max(1, this.contentHeightPx);
      if (innerHeight <= 0) {
         return 0.0F;
      } else {
         return contentHeight <= (float)innerHeight ? ((float)innerHeight - contentHeight) * 0.5F : this.resolveScrollableMinY(innerHeight, contentHeight);
      }
   }

   private float resolveMaxTrackTranslationY() {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      float contentHeight = (float)Math.max(1, this.contentHeightPx);
      if (innerHeight <= 0) {
         return 0.0F;
      } else {
         return contentHeight <= (float)innerHeight ? ((float)innerHeight - contentHeight) * 0.5F : this.resolveScrollableMaxY(innerHeight);
      }
   }

   private void finishManualClickTouch() {
      this.finishBrowseHandoff();
      this.cancelScheduledManualScrollResume();
      this.stopManualScrollFling();
      this.recycleManualVelocityTracker();
      this.manualScrollActive = false;
      this.syncPassedReveal();
      this.manualScrollDragging = false;
      this.manualPressedSourceIndex = -1;
      if (this.manualScrollNoBlur) {
         this.manualScrollNoBlur = false;
         this.refreshRowColors();
      }

      this.applyFocusDrivenGeometry(true, this.resolveSettledSourceIndex(), true);
      this.scheduleTimedLyricsFrameLoopIfNeeded();
   }

   public boolean performClick() {
      return super.performClick();
   }

   private void dispatchLyricLineClick(float localY) {
      // 点某句歌词什么都不做：一点就 seek 的误触就是这么来的。定位条只随手动滑动浮出。
      if (!this.sourceGroups.isEmpty() && this.findRowHolderIndexAtLocalY(localY) >= 0) {
         return;
      }
      if (this.blankTapListener != null) {
         this.blankTapListener.run();
      }
   }

   private void updateManualPressedSourceIndex(int sourceIndex, boolean animate) {
      int safeSourceIndex = sourceIndex >= 0 && sourceIndex < this.sourceGroups.size() ? sourceIndex : -1;
      if (this.manualPressedSourceIndex != safeSourceIndex) {
         this.manualPressedSourceIndex = safeSourceIndex;
         this.animatePressedFeedbackToSource(safeSourceIndex, animate);
      }
   }

   private void animatePressedFeedbackToSource(int sourceIndex, boolean animate) {
      this.cancelPressedFeedbackAnimator();
      int previousSourceIndex = this.pressedFeedbackSourceIndex;
      if (sourceIndex < 0) {
         if (this.pressedFeedbackSourceIndex >= 0 && !(this.pressedFeedbackProgress <= 0.001F)) {
            int releaseSourceIndex = this.pressedFeedbackSourceIndex;
            if (!animate) {
               this.setSourceGroupPressedProgress(releaseSourceIndex, 0.0F);
               this.pressedFeedbackSourceIndex = -1;
               this.pressedFeedbackProgress = 0.0F;
               this.refreshPressedFeedbackVisuals();
            } else {
               this.startPressedFeedbackAnimator(releaseSourceIndex, this.pressedFeedbackProgress, 0.0F, 170L, true);
            }
         } else {
            this.pressedFeedbackSourceIndex = -1;
            this.pressedFeedbackProgress = 0.0F;
            this.refreshPressedFeedbackVisuals();
         }
      } else {
         if (this.pressedFeedbackSourceIndex >= 0 && this.pressedFeedbackSourceIndex != sourceIndex) {
            this.setSourceGroupPressedProgress(this.pressedFeedbackSourceIndex, 0.0F);
         }

         this.pressedFeedbackSourceIndex = sourceIndex;
         if (!animate) {
            this.pressedFeedbackProgress = 1.0F;
            this.refreshPressedFeedbackVisuals();
         } else {
            float startProgress = previousSourceIndex == sourceIndex ? this.pressedFeedbackProgress : 0.0F;
            if (startProgress <= 0.001F) {
               this.setSourceGroupPressedProgress(sourceIndex, 0.0F);
            }

            this.startPressedFeedbackAnimator(sourceIndex, startProgress, 1.0F, 135L, false);
         }
      }
   }

   private void startPressedFeedbackAnimator(final int sourceIndex, float start, float end, long durationMs, final boolean clearOnEnd) {
      this.pressedFeedbackSourceIndex = sourceIndex;
      this.pressedFeedbackAnimator = com.lab.hv.RustValueAnimator.ofFloat(new float[]{start, end});
      this.pressedFeedbackAnimator.setDuration(durationMs);
      this.pressedFeedbackAnimator.setInterpolator(BezierControl.getBezierInterpolator(2));
      this.pressedFeedbackAnimator.addUpdateListener((animation) -> {
         if (this.pressedFeedbackSourceIndex == sourceIndex) {
            this.pressedFeedbackProgress = (Float)animation.getAnimatedValue();
            this.refreshPressedFeedbackVisuals();
         }
      });
      this.pressedFeedbackAnimator.addListener(new AnimatorListenerAdapter() {
         public void onAnimationEnd(Animator animation) {
            NowPlayingLyricsTickerView.this.finishPressedFeedbackAnimation(sourceIndex, clearOnEnd);
         }

         public void onAnimationCancel(Animator animation) {
            NowPlayingLyricsTickerView.this.finishPressedFeedbackAnimation(sourceIndex, clearOnEnd);
         }
      });
      this.pressedFeedbackAnimator.start();
   }

   private void finishPressedFeedbackAnimation(int sourceIndex, boolean clearOnEnd) {
      if (this.pressedFeedbackAnimator != null) {
         this.pressedFeedbackAnimator = null;
      }

      if (this.pressedFeedbackSourceIndex == sourceIndex) {
         if (clearOnEnd) {
            this.setSourceGroupPressedProgress(sourceIndex, 0.0F);
            this.pressedFeedbackSourceIndex = -1;
            this.pressedFeedbackProgress = 0.0F;
            this.refreshPressedFeedbackVisuals();
         } else {
            this.pressedFeedbackProgress = 1.0F;
            this.refreshPressedFeedbackVisuals();
         }
      }
   }

   private void cancelPressedFeedbackAnimator() {
      if (this.pressedFeedbackAnimator != null) {
         this.pressedFeedbackAnimator.cancel();
         this.pressedFeedbackAnimator = null;
      }

   }

   private void refreshPressedFeedbackVisuals() {
      if (this.pressedFeedbackSourceIndex >= 0 && this.pressedFeedbackSourceIndex < this.sourceGroups.size() && !(this.pressedFeedbackProgress <= 0.001F) && this.trackContainer.getWidth() > 0) {
         this.setSourceGroupPressedProgress(this.pressedFeedbackSourceIndex, this.pressedFeedbackProgress);
         this.layoutPressedRowCardForSource(this.pressedFeedbackSourceIndex, this.pressedFeedbackProgress);
      } else {
         this.pressedRowCardView.setVisibility(4);
         this.pressedRowCardView.setAlpha(0.0F);
         this.pressedRowCardView.setTranslationY(0.0F);
      }
   }

   private void layoutPressedRowCardForSource(int sourceIndex, float progress) {
      if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
         float contentLeft = Float.POSITIVE_INFINITY;
         float contentRight = Float.NEGATIVE_INFINITY;
         int groupTop = Integer.MAX_VALUE;
         int groupBottom = Integer.MIN_VALUE;

         for(int holderIndex = group.firstRowIndex; holderIndex <= group.lastRowIndex; ++holderIndex) {
            RowHolder holder = (RowHolder)this.rowHolders.get(holderIndex);
            contentLeft = Math.min(contentLeft, holder.row.getContentVisualLeftPx());
            contentRight = Math.max(contentRight, holder.row.getContentVisualRightPx());
            groupTop = Math.min(groupTop, holder.top);
            groupBottom = Math.max(groupBottom, holder.bottom);
         }

         if (Float.isFinite(contentLeft) && Float.isFinite(contentRight) && groupBottom > groupTop) {
            int trackWidth = this.trackContainer.getWidth();
            int cardLeft = Math.max(0, Math.round(contentLeft - this.touchPressCardHorizontalPadPx - this.touchPressCardContentMarginPx));
            int cardRight = Math.min(trackWidth, Math.round(contentRight + this.touchPressCardHorizontalPadPx + this.touchPressCardContentMarginPx));
            int cardTop = Math.max(0, Math.round((float)groupTop - this.touchPressCardTopPadPx - this.touchPressCardContentMarginPx));
            int cardBottom = Math.min(Math.max(this.contentHeightPx, groupBottom), Math.round((float)groupBottom + this.touchPressCardBottomPadPx + this.touchPressCardContentMarginPx));
            if (cardRight > cardLeft && cardBottom > cardTop) {
               if (this.pressedRowCardView.getParent() != this.trackContainer) {
                  this.trackContainer.addView(this.pressedRowCardView, 0, new FrameLayout.LayoutParams(0, 0));
               }

               this.pressedRowCardView.layout(cardLeft, cardTop, cardRight, cardBottom);
               this.pressedRowCardView.setVisibility(0);
               this.pressedRowCardView.setAlpha(this.clampAlpha(progress));
               this.pressedRowCardView.setTranslationY(this.touchPressRowSinkPx * this.clampAlpha(progress));
               this.pressedRowCardView.invalidate();
            } else {
               this.pressedRowCardView.setVisibility(4);
               this.pressedRowCardView.setAlpha(0.0F);
               this.pressedRowCardView.setTranslationY(0.0F);
            }
         } else {
            this.pressedRowCardView.setVisibility(4);
            this.pressedRowCardView.setAlpha(0.0F);
            this.pressedRowCardView.setTranslationY(0.0F);
         }
      } else {
         this.pressedRowCardView.setVisibility(4);
         this.pressedRowCardView.setAlpha(0.0F);
         this.pressedRowCardView.setTranslationY(0.0F);
      }
   }

   private void setSourceGroupPressedProgress(int sourceIndex, float progress) {
      if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
         float safeProgress = this.clampAlpha(progress);

         for(int holderIndex = group.firstRowIndex; holderIndex <= group.lastRowIndex; ++holderIndex) {
            ((RowHolder)this.rowHolders.get(holderIndex)).row.setPressedFeedbackProgress(safeProgress);
         }

      }
   }

   private int resolveSourceIndexAtLocalY(float localY) {
      int holderIndex = this.findRowHolderIndexAtLocalY(localY);
      return holderIndex >= 0 && holderIndex < this.rowHolders.size() ? ((RowHolder)this.rowHolders.get(holderIndex)).sourceIndex : -1;
   }

   private int findRowHolderIndexAtLocalY(float localY) {
      float trackY = localY - (float)this.getPaddingTop() - this.trackContainer.getTranslationY();

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         if (trackY >= (float)holder.top && trackY <= (float)holder.bottom) {
            return i;
         }
      }

      return -1;
   }

   private long resolveSeekTimeForSource(int sourceIndex) {
      if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
         return group.prepCountdown && group.prepTargetTimeMs > 0L ? group.prepTargetTimeMs : Math.max(0L, group.timeMs);
      } else {
         return -1L;
      }
   }

   private long resolvePrepCountdownStartMs(int sourceIndex, long targetTimeMs) {
      if (targetTimeMs > 0L && sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         long startMs = ((SourceGroup)this.sourceGroups.get(sourceIndex)).timeMs;
         if (startMs >= targetTimeMs) {
            startMs = Math.max(0L, targetTimeMs - 4000L);
         }

         return startMs;
      } else {
         return -1L;
      }
   }

   private float resolvePrepCountdownProgress(long startMs, long targetTimeMs, long renderPositionMs) {
      if (targetTimeMs > 0L && startMs >= 0L && startMs < targetTimeMs) {
         return renderPositionMs >= startMs && renderPositionMs < targetTimeMs ? this.clampAlpha((float)(renderPositionMs - startMs) / (float)Math.max(1L, targetTimeMs - startMs)) : -1.0F;
      } else {
         return -1.0F;
      }
   }

   private long resolvePrepRevealStartMs(long prepStartMs) {
      return prepStartMs <= 0L ? 0L : Math.max(0L, prepStartMs - PREP_REVEAL_LEAD_MS);
   }

   private float resolvePrepRevealProgress(int sourceIndex, long targetTimeMs, long renderPositionMs) {
      long startMs = this.resolvePrepCountdownStartMs(sourceIndex, targetTimeMs);
      if (startMs < 0L) {
         return 1.0F;
      } else if (startMs <= 0L || renderPositionMs >= startMs) {
         return 1.0F;
      } else {
         long revealStartMs = this.resolvePrepRevealStartMs(startMs);
         if (renderPositionMs <= revealStartMs) {
            return 0.0F;
         } else {
            float t = this.clampAlpha((float)(renderPositionMs - revealStartMs) / (float)Math.max(1L, startMs - revealStartMs));
            return this.trackScrollInterpolator.getInterpolation(t);
         }
      }
   }

   private float resolveStablePrepRevealProgress(@NonNull SourceGroup group, long renderPositionMs) {
      float progress = this.resolvePrepRevealProgress(group.sourceIndex, group.prepTargetTimeMs, renderPositionMs);
      if (!group.prepCountdown || !this.shouldStabilizeTimedVisualProgress()) {
         group.prepRevealVisualProgress = progress;
         return progress;
      }

      float stableProgress = Float.isNaN(group.prepRevealVisualProgress) ? progress : Math.max(group.prepRevealVisualProgress, progress);
      group.prepRevealVisualProgress = stableProgress;
      return stableProgress;
   }

   private boolean shouldStabilizeTimedVisualProgress() {
      return this.tickerEnabled && this.playbackRunning && !this.progressScrubbingActive;
   }

   private void clearTimedVisualProgressState() {
      for(int i = 0; i < this.sourceGroups.size(); ++i) {
         ((SourceGroup)this.sourceGroups.get(i)).prepRevealVisualProgress = Float.NaN;
      }

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         if (holder.prepCountdown) {
            holder.row.clearPrepDotsProgressState();
         }
      }

      this.appliedFocusGeometrySignature = Long.MIN_VALUE;
   }

   private void resolveAndApplyActiveSource(boolean immediate) {
      long renderPositionMs = this.resolveRenderPositionMs();
      int resolved = this.resolveCurrentSourceIndex(renderPositionMs);
      if (this.manualScrollActive) {
         int shownSourceIndex = this.browseHandoffAnimator != null ? this.browseHandoffTargetSource : this.visualSourceIndex;
         this.activeSourceIndex = resolved;
         if (resolved != shownSourceIndex) {
            this.startBrowseHandoff(resolved, renderPositionMs, immediate);
         }

         this.refreshRowAlphaState(renderPositionMs);
         this.refreshPrepCountdownRows(renderPositionMs);
      } else if (resolved < 0) {
         this.stopTrackAnimator();
         this.activeSourceIndex = -1;
         this.commitVisualSourceIndex(-1);
         this.clearSourceAlphaTransition();
         this.applyFocusDrivenGeometry(false, -1, true);
         this.refreshRowAlphaState(renderPositionMs);
         this.refreshPrepCountdownRows(renderPositionMs);
         this.clearRowLagAnimations();
         this.trackContainer.setTranslationY(this.resolveTrackTranslationY(-1));
      } else {
         int previousSourceIndex = this.activeSourceIndex;
         int previousVisualSourceIndex = this.resolveTransitionHandoffSourceIndex();
         boolean changed = resolved != previousSourceIndex;
         if (!changed) {
            this.maybeStartPreScroll(renderPositionMs);
            // refreshRowAlphaState starts with this same geometry check.
            this.refreshRowAlphaState(renderPositionMs);
            this.refreshPrepCountdownRows(renderPositionMs);
            if (this.getWidth() != 0 && this.getHeight() != 0) {
               if ((this.trackAnimator == null || !this.trackAnimator.isRunning()) && this.preScrollAnimator == null) {
                  this.trackContainer.setTranslationY(this.resolveTrackTranslationY(previousVisualSourceIndex));
               }

            } else {
               this.requestLayout();
            }
         } else {
            boolean preArrived = this.preScrollAnimator != null && this.preScrollTarget == resolved;
            boolean shouldAnimate = !immediate && !this.usesFixedCenterRainbowRail()
                  && this.tickerEnabled && this.getVisibility() == 0 && this.getAlpha() > 0.01F;
            float outgoingStartAlpha = shouldAnimate ? this.resolveCurrentDisplayedMainRowAlpha(previousVisualSourceIndex, renderPositionMs) : 1.0F;
            float incomingStartAlpha = shouldAnimate ? this.resolveSourceTransitionIncomingStartAlpha(resolved, renderPositionMs) : 1.0F;
            // A running animator is intentionally left alive until startTrackAnimatorTo().
            // That method samples and carries its velocity into the new target.
            if (!shouldAnimate || this.trackAnimator == null || !this.trackAnimator.isRunning()) {
               this.stopTrackAnimator();
            }

            this.activeSourceIndex = resolved;
            if (this.getWidth() != 0 && this.getHeight() != 0) {
               if (preArrived) {
                  // The scroll pre-roll already put the next row in place; hand the highlight over
                  // exactly on its timestamp without an extra scroll or fade flash.
                  this.clearSourceAlphaTransition();
                  this.commitVisualSourceIndex(resolved);
                  this.applyFocusDrivenGeometry(false, -1, true);
                  this.trackContainer.setTranslationY(this.resolveTrackTranslationY(resolved));
                  this.refreshRowBlurState();
                  this.refreshRowAlphaState(renderPositionMs);
                  this.refreshPrepCountdownRows(renderPositionMs);
                  this.kickLagChain();
               } else if (!shouldAnimate) {
                  this.clearSourceAlphaTransition();
                  this.clearRowLagAnimations();
                  this.commitVisualSourceIndex(resolved);
                  this.applyFocusDrivenGeometry(false, -1, true);
                  this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
                  // The rail moved to the new centre line; recompute depth blur against the
                  // final track position instead of the previous row's viewport position.
                  this.refreshRowBlurState();
                  this.refreshRowAlphaState(renderPositionMs);
                  this.refreshPrepCountdownRows(renderPositionMs);
               } else {
                  this.beginSourceAlphaTransition(previousVisualSourceIndex, resolved, outgoingStartAlpha, incomingStartAlpha);
                  this.applyFocusDrivenGeometry(false, -1, true);
                  this.refreshRowAlphaState(renderPositionMs);
                  this.refreshPrepCountdownRows(renderPositionMs);
                  float startTrackY = this.trackContainer.getTranslationY();
                  float targetTrackY = this.resolveTrackTranslationY(resolved);
                  LagSession lagSession = this.buildDirectionalLagSession(previousVisualSourceIndex, resolved, startTrackY, targetTrackY);
                  this.startTrackAnimatorTo(startTrackY, targetTrackY, lagSession, resolved, previousVisualSourceIndex);
               }
            } else {
               this.commitVisualSourceIndex(resolved);
               this.applyFocusDrivenGeometry(false, -1, true);
               this.refreshRowAlphaState(renderPositionMs);
               this.refreshPrepCountdownRows(renderPositionMs);
               this.requestLayout();
            }
         }
      }
      this.invalidateFocusOverlay();
   }

   private void rebuildRows() { this.rebuildRowsNow(); }

   private boolean rowBuildActive;
   private volatile long rowBuildGeneration;
   private final ExecutorService rowWrapExecutor = createLyricsParseExecutor();
   private List<List<String>> wrappedMainRows;
   private List<List<String>> wrappedTranslationRows;
   private int rowBuildCursor;
   @Nullable private Runnable rowBuildOnPrepared;
   private FrameLayout rowBuildContainer;
   private long rowBuildMeanCostNs=400_000L;
   private float[] rowBuildOldTranslation=new float[0];
   private List<String> rowBuildFallback=Collections.emptyList();
   private final android.view.Choreographer.FrameCallback rowBuildFrame=this::advanceRowPreload;

   private void rebuildRowsNow() {
      ++this.rowBuildGeneration;
      this.rowBuildActive=false;
      android.view.Choreographer.getInstance().removeFrameCallback(this.rowBuildFrame);
      this.finishBrowseHandoff();
      this.stopTrackAnimator();
      this.clearRowLagAnimations();
      this.clearCachedKaraokeHighlightState();
      this.cancelPressedFeedbackAnimator();
      this.manualPressedSourceIndex = -1;
      this.pressedFeedbackSourceIndex = -1;
      this.pressedFeedbackProgress = 0.0F;
      this.rowBuildOldTranslation = this.translationRowProgress;
      this.recycleRowHoldersToPool();
      this.rowHolders.clear();
      this.sourceGroups.clear();
      this.prepSourceGroups.clear();
      this.trackContainer.removeAllViews();
      this.trackContainer.addView(this.pressedRowCardView, new FrameLayout.LayoutParams(0, 0));
      this.pressedRowCardView.setVisibility(4);
      this.pressedRowCardView.setAlpha(0.0F);
      this.pressedRowCardView.setTranslationY(0.0F);
      this.lastRowsMeasureWidthPx = -1;

      this.rowBuildCursor=0;
      this.rowBuildContainer=new FrameLayout(this.getContext());
      this.rowBuildFallback=!this.plainLines.isEmpty()?this.plainLines:Collections.singletonList(AppStrings.get(string.ui_lyrics_empty));
      this.rowBuildActive=true;
      this.wrappedMainRows=null;
      this.wrappedTranslationRows=null;
      final long generation=this.rowBuildGeneration;
      final long parseToken=this.lyricsParseToken;
      final float mainSize=this.charTextPx, subtitleSize=this.translationCharTextPx;
      final LyricRowWrapper wrapper=new LyricRowWrapper(this.wrapMeasurePaint,
            this.resolveRowAvailableWidthPx()-this.rowRightReservePx, this.dpF(40f));
      final List<String> main=new ArrayList<>(), subtitles=new ArrayList<>();
      for(int i=0;i<this.rowBuildCount();i++) {
         boolean timed=!this.timedLines.isEmpty();
         TimedLine line=timed?(TimedLine)this.timedLines.get(i):null;
         main.add(timed?line.text:this.rowBuildFallback.get(i));
         List<String> translations=timed?this.timedTranslations:this.plainTranslations;
         subtitles.add((line!=null&&line.prepCountdown)||i>=translations.size()?null:translations.get(i));
      }
      this.rowWrapExecutor.execute(()->{
         try {
            List<List<String>> wrapped=new ArrayList<>(main.size()), translated=new ArrayList<>(main.size());
            for(int i=0;i<main.size();i++) {
               if(generation!=this.rowBuildGeneration)return;
               wrapped.add(wrapper.split(main.get(i),8,mainSize));
               translated.add(wrapper.split(subtitles.get(i),16,subtitleSize));
            }
            this.lyricsMainHandler.post(()->{
               if(generation!=this.rowBuildGeneration||parseToken!=this.lyricsParseToken)return;
               this.wrappedMainRows=wrapped;this.wrappedTranslationRows=translated;
               if(this.isAttachedToWindow())android.view.Choreographer.getInstance().postFrameCallback(this.rowBuildFrame);
            });
         } catch(RuntimeException error) {
            this.lyricsMainHandler.post(()->{
               if(generation==this.rowBuildGeneration)this.failMonetLines(parseToken,error);
            });
         }
      });
   }
   private int rowBuildCount(){return this.timedLines.isEmpty()?this.rowBuildFallback.size():this.timedLines.size();}
   private void appendNextPreloadSource(){
      int index=this.rowBuildCursor++;
      if(this.timedLines.isEmpty())this.appendPlainSource(index,this.rowBuildFallback);else this.appendTimedSource(index);
   }
   private void advanceRowPreload(long frameTimeNs){
      if(!this.rowBuildActive||this.wrappedMainRows==null||!this.isAttachedToWindow())return;
      long generation=this.rowBuildGeneration;
      android.view.Display display=this.getDisplay();
      float hz=display==null?60f:display.getRefreshRate();
      long period=(long)(1_000_000_000d/Math.max(1f,hz));
      int remaining=this.rowBuildCount()-this.rowBuildCursor;
      int quota=com.lab.hv.util.NativeKernels.lyricPreloadQuota(period,System.nanoTime()-frameTimeNs,
            this.rowBuildMeanCostNs,remaining);
      long start=System.nanoTime();int built=0;
      // The loading screen waits for these rows, so a late frame must not starve preparation.
      // Keep the work sliced, but prepare at least one source row per callback.
      if(remaining>0)quota=Math.max(1,quota);
      while(built<quota&&this.rowBuildCursor<this.rowBuildCount()){
         this.appendNextPreloadSource();built++;
         if(System.nanoTime()-start>=Math.min(2_000_000L,period/8))break;
      }
      if(built>0){
         this.rowBuildMeanCostNs=Math.max(100_000L,(this.rowBuildMeanCostNs*3+(System.nanoTime()-start)/built)/4);
      }
      if(this.rowBuildCursor<this.rowBuildCount()){
         android.view.Choreographer.getInstance().postFrameCallback(this.rowBuildFrame);return;
      }
      this.finishRowsRebuild(this.rowBuildOldTranslation);this.rowBuildActive=false;
      this.activeSourceIndex=-1;this.visualSourceIndex=-1;
      this.resolveAndApplyActiveSource(true);this.scheduleTimedLyricsFrameLoopIfNeeded();
      // Listeners may synchronously replace lyrics and start another build. Take this
      // completion before dispatch, and never consume the next build's reveal callback.
      Runnable prepared=this.rowBuildOnPrepared;this.rowBuildOnPrepared=null;
      this.dispatchTranslationStateChangedIfNeeded();
      if(generation!=this.rowBuildGeneration)return;
      this.dispatchRowsReady();
      if(generation!=this.rowBuildGeneration)return;
      if(prepared!=null)this.prepareForRevealFrame(()->{
         if(generation==this.rowBuildGeneration&&!this.rowBuildActive)prepared.run();
      });
   }
   private void appendTimedSource(int sourceIndex){

            TimedLine line = (TimedLine)this.timedLines.get(sourceIndex);
            boolean prepCountdown = line.prepCountdown;
            List<String> rows = this.wrappedMainRows.get(sourceIndex);
            if (rows.isEmpty()) {
               rows = Collections.singletonList(" ");
            }

            int firstMainRowIndex = this.rowHolders.size();
            int mainRowCount = rows.size();
            int lineSearchUtf16 = 0;
            int fallbackLineCodePointCursor = 0;

            for(int rowIndex = 0; rowIndex < rows.size(); ++rowIndex) {
               String rowText = (String)rows.get(rowIndex);
               RowSourceMatch sourceMatch = this.resolveRowSourceMatch(line.text, rowText, lineSearchUtf16, fallbackLineCodePointCursor);
               CharRowFrame rowFrame = this.obtainRowFrame(false);
               rowFrame.setPrepDotsMode(prepCountdown);
               rowFrame.setRowText(rowText);
               this.rowBuildContainer.addView(rowFrame, new FrameLayout.LayoutParams(-1, this.rowHeightPx));
               this.rowHolders.add(new RowHolder(sourceIndex, 0, 0, false, prepCountdown, line.prepTargetTimeMs, sourceMatch.startCodePoint, sourceMatch.codePointCount, rowFrame));
               lineSearchUtf16 = sourceMatch.nextSearchUtf16;
               fallbackLineCodePointCursor = line.text.codePointCount(0, lineSearchUtf16);
            }

            int firstTranslationRowIndex = -1;
            int translationRowCount = 0;
            String translation = prepCountdown ? null : (sourceIndex < this.timedTranslations.size() ? (String)this.timedTranslations.get(sourceIndex) : null);
            if (!TextUtils.isEmpty(translation)) {
               List<String> trRows = this.wrappedTranslationRows.get(sourceIndex);
               if (trRows.isEmpty()) {
                  trRows = Collections.singletonList(" ");
               }

               firstTranslationRowIndex = this.rowHolders.size();
               translationRowCount = trRows.size();
               int translationSearchUtf16 = 0;
               int fallbackTranslationCodePointCursor = 0;

               for(int rowIndex = 0; rowIndex < trRows.size(); ++rowIndex) {
                  String trRowText = (String)trRows.get(rowIndex);
                  RowSourceMatch sourceMatch = this.resolveRowSourceMatch(translation, trRowText, translationSearchUtf16, fallbackTranslationCodePointCursor);
                  CharRowFrame trRow = this.obtainRowFrame(true);
                  trRow.setPrepDotsMode(false);
                  trRow.setRowText(trRowText);
                  this.rowBuildContainer.addView(trRow, new FrameLayout.LayoutParams(-1, this.translationRowHeightPx));
                  this.rowHolders.add(new RowHolder(sourceIndex, 0, 0, true, false, -1L, sourceMatch.startCodePoint, sourceMatch.codePointCount, trRow));
                  translationSearchUtf16 = sourceMatch.nextSearchUtf16;
                  fallbackTranslationCodePointCursor = translation.codePointCount(0, translationSearchUtf16);
               }
            }

            int lastRowIndex = this.rowHolders.size() - 1;
            SourceGroup sourceGroup = new SourceGroup(line.timeMs, sourceIndex, firstMainRowIndex, mainRowCount, firstTranslationRowIndex, translationRowCount, firstMainRowIndex, lastRowIndex, 0.0F, prepCountdown, line.prepTargetTimeMs);
            this.sourceGroups.add(sourceGroup);
            if (prepCountdown) {
               this.prepSourceGroups.add(sourceGroup);
            }
         
   }
   private void appendPlainSource(int sourceIndex,List<String> fallbackLines){

            List<String> rows = this.wrappedMainRows.get(sourceIndex);
            if (rows.isEmpty()) {
               rows = Collections.singletonList(" ");
            }

            int firstMainRowIndex = this.rowHolders.size();
            int mainRowCount = rows.size();
            int lineSearchUtf16 = 0;
            int fallbackLineCodePointCursor = 0;
            String fallbackLine = (String)fallbackLines.get(sourceIndex);

            for(int rowIndex = 0; rowIndex < rows.size(); ++rowIndex) {
               String rowText = (String)rows.get(rowIndex);
               RowSourceMatch sourceMatch = this.resolveRowSourceMatch(fallbackLine, rowText, lineSearchUtf16, fallbackLineCodePointCursor);
               CharRowFrame rowFrame = this.obtainRowFrame(false);
               rowFrame.setPrepDotsMode(false);
               rowFrame.setRowText(rowText);
               this.rowBuildContainer.addView(rowFrame, new FrameLayout.LayoutParams(-1, this.rowHeightPx));
               this.rowHolders.add(new RowHolder(sourceIndex, 0, 0, false, false, -1L, sourceMatch.startCodePoint, sourceMatch.codePointCount, rowFrame));
               lineSearchUtf16 = sourceMatch.nextSearchUtf16;
               fallbackLineCodePointCursor = fallbackLine.codePointCount(0, lineSearchUtf16);
            }

            int firstTranslationRowIndex = -1;
            int translationRowCount = 0;
            String translation = sourceIndex < this.plainTranslations.size() ? (String)this.plainTranslations.get(sourceIndex) : null;
            if (!TextUtils.isEmpty(translation)) {
               List<String> trRows = this.wrappedTranslationRows.get(sourceIndex);
               if (trRows.isEmpty()) {
                  trRows = Collections.singletonList(" ");
               }

               firstTranslationRowIndex = this.rowHolders.size();
               translationRowCount = trRows.size();
               int translationSearchUtf16 = 0;
               int fallbackTranslationCodePointCursor = 0;

               for(int rowIndex = 0; rowIndex < trRows.size(); ++rowIndex) {
                  String trRowText = (String)trRows.get(rowIndex);
                  RowSourceMatch sourceMatch = this.resolveRowSourceMatch(translation, trRowText, translationSearchUtf16, fallbackTranslationCodePointCursor);
                  CharRowFrame trRow = this.obtainRowFrame(true);
                  trRow.setPrepDotsMode(false);
                  trRow.setRowText(trRowText);
                  this.rowBuildContainer.addView(trRow, new FrameLayout.LayoutParams(-1, this.translationRowHeightPx));
                  this.rowHolders.add(new RowHolder(sourceIndex, 0, 0, true, false, -1L, sourceMatch.startCodePoint, sourceMatch.codePointCount, trRow));
                  translationSearchUtf16 = sourceMatch.nextSearchUtf16;
                  fallbackTranslationCodePointCursor = translation.codePointCount(0, translationSearchUtf16);
               }
            }

            int lastRowIndex = this.rowHolders.size() - 1;
            this.sourceGroups.add(new SourceGroup(-1L, sourceIndex, firstMainRowIndex, mainRowCount, firstTranslationRowIndex, translationRowCount, firstMainRowIndex, lastRowIndex, 0.0F, false, -1L));
         
   }
   private void finishRowsRebuild(float[] oldTranslationProgress){
      if(this.rowBuildContainer!=this.trackContainer){
         // Attach already prepared rows once; hidden preloading never invalidates the whole
         // window for each new glyph View. No text, translation or karaoke timing is omitted.
         // Removing child zero repeatedly shifts the remaining array for every row.
         // Keep order from rowHolders, detach once, and coalesce the parent layout request.
         this.rowBuildContainer.removeAllViews();
         this.trackContainer.suppressLayout(true);
         try {
            for (RowHolder holder : this.rowHolders) this.trackContainer.addView(holder.row);
         } finally { this.trackContainer.suppressLayout(false); }
      }
      int translationCount = 0;

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         if (((RowHolder)this.rowHolders.get(i)).translation) {
            ++translationCount;
         }
      }

      this.translationIndexByHolder = new int[this.rowHolders.size()];

      for(int i = 0; i < this.translationIndexByHolder.length; ++i) {
         this.translationIndexByHolder[i] = -1;
      }

      this.translationRowProgress = new float[translationCount];
      this.translationGeometryVersion++;
      this.translationSourceByIndex = new int[translationCount];
      int cursor = 0;

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         if (((RowHolder)this.rowHolders.get(i)).translation) {
            this.translationIndexByHolder[i] = cursor;
            this.translationSourceByIndex[cursor] = ((RowHolder)this.rowHolders.get(i)).sourceIndex;
            if (cursor < oldTranslationProgress.length) {
               this.translationRowProgress[cursor] = this.clampAlpha(oldTranslationProgress[cursor]);
            } else {
               this.translationRowProgress[cursor] = this.translationVisible ? 1.0F : 0.0F;
            }

            ++cursor;
         }
      }

      if (translationCount == 0) {
         this.translationVisibilityProgress = this.translationVisible ? 1.0F : 0.0F;
      }

      this.refreshKaraokeGlyphLiftConfiguration();
      this.appliedFocusGeometrySignature = Long.MIN_VALUE;
      this.updateDynamicRowGeometry();
      long renderPositionMs = this.resolveRenderPositionMs();
      this.refreshRowColors();
      this.refreshRowAlphaState(renderPositionMs);
      this.refreshPrepCountdownRows(renderPositionMs);
      this.requestLayout();
   }

   private void updateDynamicRowGeometry() {
      boolean metricsChanged = this.geometryRowHeight != this.rowHeightPx
            || this.geometryWrapGap != this.wrapRowGapPx
            || this.geometryTranslationHeight != this.translationRowHeightPx
            || this.geometryTranslationTopGap != this.translationTopGapPx
            || this.geometryTranslationWrapGap != this.translationWrapRowGapPx
            || this.geometrySentenceGap != this.sentenceGapPx;
      this.geometryRowHeight = this.rowHeightPx;
      this.geometryWrapGap = this.wrapRowGapPx;
      this.geometryTranslationHeight = this.translationRowHeightPx;
      this.geometryTranslationTopGap = this.translationTopGapPx;
      this.geometryTranslationWrapGap = this.translationWrapRowGapPx;
      this.geometrySentenceGap = this.sentenceGapPx;
      int topCursor = this.trackEdgeSpacerPx;
      int lastSentenceGapPx = 0;
      long renderPositionMs = this.resolveRenderPositionMs();

      for(int i = 0; i < this.sourceGroups.size(); ++i) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
         // 聚焦放大（+4%）只由 setContentPresentationScale 以 transform 呈现，不占布局。
         // 以前这里把 1+0.04*focusProgress 乘进行高/换行间距/译文行高再取整：换行过渡的
         // 几百毫秒里 focusProgress 逐帧变化，取整后的行高在相邻两个整数之间反复来回
         // （例如 44px↔45px），contentHeightPx 每帧都变一次，轨道目标每帧跟着变，整块
         // 文字就上下抖一下——这正是"这一句唱完、下一句接上"那一瞬间的整体抖动。
         float controlScale = 1.0F;
         // 预排展开进度以前也乘进行高/换行间距/句距再取整：下一句在唱前几秒"长出来"的
         // 过程中，行高每帧都换一个整数，contentHeightPx 与后面每一句的 topYInTrack 跟着
         // 每帧变——整块歌词被一行一行地推着上下抖。行高必须恒定，展开改由 alpha 淡入表达。
         if (group.prepCountdown) {
            group.geometryPrepReveal = this.resolveStablePrepRevealProgress(group, renderPositionMs);
         }
         // A focus change changes only the outgoing/incoming sentence's local geometry.
         // Later sentences keep their exact integer row frames, shifted by the prefix delta.
         // Translation cascades and countdowns retain their original per-row rounding below.
         if (!metricsChanged && group.geometryControlScale == controlScale
               && (group.translationRowCount == 0
                     || group.geometryTranslationVersion == this.translationGeometryVersion)) {
            int delta = topCursor - group.geometryTopPx;
            if (delta != 0) {
               for (int r = group.firstRowIndex; r <= group.lastRowIndex; r++) {
                  RowHolder holder = (RowHolder)this.rowHolders.get(r);
                  holder.top += delta;
                  holder.bottom += delta;
               }
            }
            group.geometryTopPx = topCursor;
            group.topYInTrack = (float)topCursor;
            topCursor += group.geometryHeightPx;
            lastSentenceGapPx = group.geometrySentenceGapPx;
            continue;
         }
         group.geometryTopPx = topCursor;
         int scaledMainRowHeightPx = Math.max(1, Math.round((float)this.rowHeightPx * controlScale));
         int scaledWrapRowGapPx = Math.max(0, Math.round((float)this.wrapRowGapPx * controlScale));
         float scaledTranslationTopGapPx = (float)this.translationTopGapPx * controlScale;
         float scaledTranslationRowHeightPx = (float)this.translationRowHeightPx * controlScale;
         float scaledTranslationWrapGapPx = (float)this.translationWrapRowGapPx * controlScale;
         group.topYInTrack = (float)topCursor;

         for(int rowIndex = 0; rowIndex < group.mainRowCount; ++rowIndex) {
            RowHolder holder = (RowHolder)this.rowHolders.get(group.firstMainRowIndex + rowIndex);
            int rowHeight = scaledMainRowHeightPx;
            holder.top = topCursor;
            holder.bottom = topCursor + rowHeight;
            topCursor = holder.bottom;
            if (rowIndex < group.mainRowCount - 1) {
               topCursor += scaledWrapRowGapPx;
            }
         }

         if (group.translationRowCount > 0 && group.firstTranslationRowIndex >= 0) {
            float firstProgress = this.resolveTranslationRowProgressByHolderIndex(group.firstTranslationRowIndex);
            topCursor += Math.round(scaledTranslationTopGapPx * firstProgress);

            for(int rowIndex = 0; rowIndex < group.translationRowCount; ++rowIndex) {
               int holderIndex = group.firstTranslationRowIndex + rowIndex;
               RowHolder holder = (RowHolder)this.rowHolders.get(holderIndex);
               float rowProgress = this.resolveTranslationRowProgressByHolderIndex(holderIndex);
               int rowHeight = Math.max(0, Math.round(scaledTranslationRowHeightPx * rowProgress));
               holder.top = topCursor;
               holder.bottom = topCursor + rowHeight;
               topCursor = holder.bottom;
               if (rowIndex < group.translationRowCount - 1) {
                  int nextHolderIndex = holderIndex + 1;
                  float nextProgress = this.resolveTranslationRowProgressByHolderIndex(nextHolderIndex);
                  float gapProgress = Math.min(rowProgress, nextProgress);
                  topCursor += Math.round(scaledTranslationWrapGapPx * gapProgress);
               }
            }
         }

         lastSentenceGapPx = this.sentenceGapPx;
         topCursor += lastSentenceGapPx;
         group.geometryHeightPx = topCursor - group.geometryTopPx;
         group.geometrySentenceGapPx = lastSentenceGapPx;
         group.geometryControlScale = controlScale;
         group.geometryTranslationVersion = this.translationGeometryVersion;
      }

      if (!this.sourceGroups.isEmpty()) {
         topCursor -= lastSentenceGapPx;
      }

      topCursor += this.trackEdgeSpacerPx;
      this.contentHeightPx = Math.max(1, topCursor);
      if (this.translationRowProgress.length == 0) {
         this.translationVisibilityProgress = this.translationVisible ? 1.0F : 0.0F;
      } else {
         float sum = 0.0F;

         for(int i = 0; i < this.translationRowProgress.length; ++i) {
            sum += this.clampAlpha(this.translationRowProgress[i]);
         }

         this.translationVisibilityProgress = this.clampAlpha(sum / (float)this.translationRowProgress.length);
      }
   }

   private float resolveSourceControlFocusProgress(int sourceIndex, boolean prepCountdown) {
      if (!prepCountdown && !this.manualScrollActive && sourceIndex >= 0) {
         if (this.sourceAlphaTransitionActive) {
            if (sourceIndex == this.sourceAlphaTransitionFrom) {
               return 1.0F - this.clampAlpha(this.sourceAlphaTransitionProgress);
            }

            if (sourceIndex == this.sourceAlphaTransitionTo) {
               return this.clampAlpha(this.sourceAlphaTransitionProgress);
            }
         }

         return sourceIndex == this.resolveSettledSourceIndex() ? 1.0F : 0.0F;
      } else {
         return 0.0F;
      }
   }

   private void applyFocusDrivenGeometry(boolean preserveTrackTranslation, int anchorSourceIndex, boolean force) {
      long signature = this.buildFocusGeometrySignature();
      if (force || signature != this.appliedFocusGeometrySignature) {
         float previousTrackTranslationY = this.trackContainer.getTranslationY();
         float anchorTopBefore = anchorSourceIndex >= 0 ? this.resolveSourceTopYInTrack(anchorSourceIndex) : Float.NaN;
         this.updateDynamicRowGeometry();
         this.measureTrackContainerToCurrentGeometry();
         this.layoutDynamicRowsIfPossible();
         this.refreshRowContentPresentationScale();
         this.layoutNonLyricHintIfPossible();
         if (preserveTrackTranslation && anchorSourceIndex >= 0 && !Float.isNaN(anchorTopBefore)) {
            float anchorTopAfter = this.resolveSourceTopYInTrack(anchorSourceIndex);
            if (!Float.isNaN(anchorTopAfter)) {
               this.trackContainer.setTranslationY(this.clampTrackTranslationY(previousTrackTranslationY + (anchorTopBefore - anchorTopAfter)));
            }
         }

         this.refreshPressedFeedbackVisuals();
         this.appliedFocusGeometrySignature = signature;
      }
   }

   private void refreshRowContentPresentationScale() {
      for (int i = 0; i < this.sourceGroups.size(); i++) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
         float focusProgress = this.resolveSourceControlFocusProgress(group.sourceIndex, group.prepCountdown);
         float presentationScale = 1.0F + 0.04F * focusProgress;
         float passedProgress = this.resolvePassedSourceVisualProgress(group.sourceIndex);
         if (passedProgress > 0.0F) {
            presentationScale *= 1.0F + (PASSED_SOURCE_MIN_SCALE - 1.0F) * passedProgress;
         }
         // 和行内那层一样按台阶比较：不然每一帧的微小变化都会传导成一次整行字形重排。
         // 这里的台阶必须比行内那层（0.005）细得多：组值还要负责"记住最终目标"，
         // 用同一档 0.005 会把过渡最后一步丢掉，放大永远收不到 4%，各句还停在不同的档上。
         if (Math.abs(group.presentationScale - presentationScale) < 0.0005F) continue;
         group.presentationScale = presentationScale;
         for (int r = group.firstRowIndex; r <= group.lastRowIndex; r++) {
            ((RowHolder)this.rowHolders.get(r)).row.setContentPresentationScale(presentationScale);
         }
      }
   }

   private long buildFocusGeometrySignature() {
      long signature = 17L;
      signature = signature * 31L + (this.manualScrollActive ? 1L : 0L);
      // 这里只放"会改变行框架"的量。sourceAlphaTransition*、passedRevealProgress 是逐帧
      // 连续的过渡值，以前也进了签名，导致换行的几百毫秒里每一帧都判定几何变了，于是每帧
      // 重新 measure + layout 全部行 view（并重启轨道动画），中低端机上就是整块文字在抖、
      // 顺带掉帧。聚焦进度现在只影响 setContentPresentationScale，不再需要重建几何。
      signature = signature * 31L + (long)this.visualSourceIndex + 3L;
      signature = signature * 31L + (this.progressScrubbingActive ? 1L : 0L);
      signature = signature * 31L + (long)this.resolveSettledSourceIndex() + 3L;
      signature = signature * 31L + this.buildPrepRevealGeometrySignature(this.resolveRenderPositionMs());
      return signature;
   }

   private long buildPrepRevealGeometrySignature(long renderPositionMs) {
      // 预排展开进度已经不进几何（行高恒定，展开只走 alpha），所以它对几何签名贡献恒为 0。
      // 以前这里把进度按千分位塞进签名，倒计时那几秒里签名每帧都变，于是每帧重新 measure
      // 全部行——这才是"下一句接上时整块抖"的持续来源。
      return 0L;
   }

   private int makeRowWidthMeasureSpec(int logicalWidthPx) {
      int overflowPx = this.rowBlurBoundsOverflowPx * 2;
      return MeasureSpec.makeMeasureSpec(Math.max(1, logicalWidthPx + overflowPx), 1073741824);
   }

   private int makeRowHeightMeasureSpec(int logicalHeightPx) {
      int overflowPx = this.rowBlurBoundsOverflowPx * 2;
      return MeasureSpec.makeMeasureSpec(Math.max(1, logicalHeightPx + overflowPx), 1073741824);
   }

   private void measureTrackContainerToCurrentGeometry() {
      int innerWidth = Math.max(0, this.getWidth() - this.getPaddingLeft() - this.getPaddingRight());
      int innerHeight = Math.max(0, this.getHeight() - this.getPaddingTop() - this.getPaddingBottom());
      if (innerWidth > 0 && innerHeight > 0) {
         this.trackContainer.measure(MeasureSpec.makeMeasureSpec(innerWidth, 1073741824), MeasureSpec.makeMeasureSpec(Math.max(1, this.contentHeightPx), 1073741824));
      }
   }

   private void layoutDynamicRowsIfPossible() {
      int left = this.getPaddingLeft();
      int top = this.getPaddingTop();
      int right = this.getWidth() - this.getPaddingRight();
      int bottom = this.getHeight() - this.getPaddingBottom();
      int width = Math.max(0, right - left);
      int height = Math.max(0, bottom - top);
      if (width > 0 && height > 0) {
         this.trackContainer.layout(left, top, left + width, top + Math.max(1, this.contentHeightPx));
         int overflowPx = this.rowBlurBoundsOverflowPx;

         for(int i = 0; i < this.rowHolders.size(); ++i) {
            RowHolder holder = (RowHolder)this.rowHolders.get(i);
            int rowLeft = -overflowPx;
            int rowTop = holder.top - overflowPx;
            int rowRight = width + overflowPx;
            int rowBottom = holder.bottom + overflowPx;
            boolean layoutRequested = holder.row.isLayoutRequested();
            if (layoutRequested) {
               // RowTrackLayout does not measure rows; a row whose glyphs asked for layout is
               // measured here at the frame it is about to get.
               holder.row.measure(MeasureSpec.makeMeasureSpec(rowRight - rowLeft, 1073741824), MeasureSpec.makeMeasureSpec(Math.max(0, rowBottom - rowTop), 1073741824));
            }

            if (layoutRequested || holder.row.isLayoutRequested()
                  || holder.row.getLeft() != rowLeft || holder.row.getTop() != rowTop
                  || holder.row.getRight() != rowRight || holder.row.getBottom() != rowBottom) {
               holder.row.layout(rowLeft, rowTop, rowRight, rowBottom);
            }
         }

         if (this.presentationProgress < 0.9999F) {
            this.applyPresentationToRows();
         }

         this.refreshPressedFeedbackVisuals();
      }
   }

   private void layoutNonLyricHintIfPossible() {
      int left = this.getPaddingLeft();
      int top = this.getPaddingTop();
      int right = this.getWidth() - this.getPaddingRight();
      int bottom = this.getHeight() - this.getPaddingBottom();
      int width = Math.max(0, right - left);
      int height = Math.max(0, bottom - top);
      if (width > 0 && height > 0) {
         int hintW = Math.min(width, this.nonLyricHintView.getMeasuredWidth());
         int hintH = this.nonLyricHintView.getMeasuredHeight();
         int hintTop = top + Math.max(0, Math.round(this.edgeFadeTopPx + this.nonLyricHintTopOffsetPx));
         int maxHintTop = Math.max(top, bottom - hintH);
         if (hintTop > maxHintTop) {
            hintTop = maxHintTop;
         }

         this.nonLyricHintView.layout(left, hintTop, left + hintW, hintTop + hintH);

      }
   }

   private void animateTranslationToggle(float targetProgress) {
      this.cancelTranslationToggleAnimator();
      final float endProgress = this.clampAlpha(targetProgress);
      if (this.translationRowProgress.length == 0) {
         this.translationVisibilityProgress = endProgress;
         this.updateDynamicRowGeometry();
         this.refreshRowAlphaState(this.resolveRenderPositionMs());
         this.refreshPrepCountdownRows(this.resolveRenderPositionMs());
         this.layoutDynamicRowsIfPossible();
         this.layoutNonLyricHintIfPossible();
         if (this.trackAnimator == null || !this.trackAnimator.isRunning()) {
            this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
         }

         this.invalidate();
      } else {
         float[] startRowProgress = new float[this.translationRowProgress.length];
         System.arraycopy(this.translationRowProgress, 0, startRowProgress, 0, this.translationRowProgress.length);
         boolean allSettled = true;

         for(int i = 0; i < startRowProgress.length; ++i) {
            if (Math.abs(startRowProgress[i] - endProgress) > 0.001F) {
               allSettled = false;
               break;
            }
         }

         if (!allSettled) {
            final long token = (long)(++this.translationToggleToken);
            int rowCount = this.translationRowProgress.length;
            int anchorRowIndex = this.resolveTranslationToggleAnchorRowIndex();
            long[] rowDelayMs = new long[rowCount];
            long maxRowDelayMs = 0L;

            for(int i = 0; i < rowCount; ++i) {
               int distance = anchorRowIndex < 0 ? i : Math.abs(i - anchorRowIndex);
               long delay = (long)distance * 0L;
               rowDelayMs[i] = delay;
               if (delay > maxRowDelayMs) {
                  maxRowDelayMs = delay;
               }
            }

            long totalDurationMs = 500L + maxRowDelayMs;
            final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(new float[]{0.0F, 1.0F});
            this.translationToggleAnimator = animator;
            animator.setDuration(totalDurationMs);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener((a) -> {
               if (token == (long)this.translationToggleToken && this.translationToggleAnimator == animator) {
                  float master = (Float)a.getAnimatedValue();
                  long elapsedMs = (long)Math.round(master * (float)totalDurationMs);
                  this.translationGeometryVersion++;

                  for(int i = 0; i < this.translationRowProgress.length; ++i) {
                     float local = this.clampAlpha((float)(elapsedMs - rowDelayMs[i]) / (float)Math.max(1L, 500L));
                     float eased = this.translationToggleInterpolator.getInterpolation(local);
                     this.translationRowProgress[i] = startRowProgress[i] + (endProgress - startRowProgress[i]) * eased;
                  }

                  this.updateDynamicRowGeometry();
                  long renderPositionMs = this.resolveRenderPositionMs();
                  this.refreshRowAlphaState(renderPositionMs);
                  this.refreshPrepCountdownRows(renderPositionMs);
                  this.layoutDynamicRowsIfPossible();
                  this.layoutNonLyricHintIfPossible();
                  if (this.trackAnimator == null || !this.trackAnimator.isRunning()) {
                     this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
                  }

                  this.postInvalidateOnAnimation();
               }
            });
            animator.addListener(new AnimatorListenerAdapter() {
               public void onAnimationEnd(Animator animation) {
                  if (token == (long)NowPlayingLyricsTickerView.this.translationToggleToken && NowPlayingLyricsTickerView.this.translationToggleAnimator == animator) {
                     NowPlayingLyricsTickerView.this.translationToggleAnimator = null;
                     NowPlayingLyricsTickerView.this.setAllTranslationRowProgress(endProgress);
                     NowPlayingLyricsTickerView.this.translationVisibilityProgress = endProgress;
                     NowPlayingLyricsTickerView.this.updateDynamicRowGeometry();
                     long renderPositionMs = NowPlayingLyricsTickerView.this.resolveRenderPositionMs();
                     NowPlayingLyricsTickerView.this.refreshRowAlphaState(renderPositionMs);
                     NowPlayingLyricsTickerView.this.refreshPrepCountdownRows(renderPositionMs);
                     NowPlayingLyricsTickerView.this.layoutDynamicRowsIfPossible();
                     NowPlayingLyricsTickerView.this.layoutNonLyricHintIfPossible();
                     if (NowPlayingLyricsTickerView.this.trackAnimator == null || !NowPlayingLyricsTickerView.this.trackAnimator.isRunning()) {
                        NowPlayingLyricsTickerView.this.trackContainer.setTranslationY(NowPlayingLyricsTickerView.this.resolveTrackTranslationY(NowPlayingLyricsTickerView.this.resolveSettledSourceIndex()));
                     }

                     NowPlayingLyricsTickerView.this.invalidate();
                  }
               }

               public void onAnimationCancel(Animator animation) {
                  if (token == (long)NowPlayingLyricsTickerView.this.translationToggleToken && NowPlayingLyricsTickerView.this.translationToggleAnimator == animator) {
                     NowPlayingLyricsTickerView.this.translationToggleAnimator = null;
                     NowPlayingLyricsTickerView.this.updateDynamicRowGeometry();
                     long renderPositionMs = NowPlayingLyricsTickerView.this.resolveRenderPositionMs();
                     NowPlayingLyricsTickerView.this.refreshRowAlphaState(renderPositionMs);
                     NowPlayingLyricsTickerView.this.refreshPrepCountdownRows(renderPositionMs);
                     NowPlayingLyricsTickerView.this.layoutDynamicRowsIfPossible();
                     NowPlayingLyricsTickerView.this.layoutNonLyricHintIfPossible();
                     if (NowPlayingLyricsTickerView.this.trackAnimator == null || !NowPlayingLyricsTickerView.this.trackAnimator.isRunning()) {
                        NowPlayingLyricsTickerView.this.trackContainer.setTranslationY(NowPlayingLyricsTickerView.this.resolveTrackTranslationY(NowPlayingLyricsTickerView.this.resolveSettledSourceIndex()));
                     }

                  }
               }
            });
            animator.start();
         } else {
            this.translationVisibilityProgress = endProgress;
            this.updateDynamicRowGeometry();
            long renderPositionMs = this.resolveRenderPositionMs();
            this.refreshRowAlphaState(renderPositionMs);
            this.refreshPrepCountdownRows(renderPositionMs);
            this.layoutDynamicRowsIfPossible();
            this.layoutNonLyricHintIfPossible();
            if (this.trackAnimator == null || !this.trackAnimator.isRunning()) {
               this.trackContainer.setTranslationY(this.resolveTrackTranslationY(this.resolveSettledSourceIndex()));
            }

            this.invalidate();
         }
      }
   }

   private int resolveTranslationToggleAnchorRowIndex() {
      if (this.translationRowProgress.length == 0) {
         return -1;
      } else {
         int anchorSourceIndex = this.resolveSettledSourceIndex();
         if (anchorSourceIndex < 0 || anchorSourceIndex >= this.sourceGroups.size()) {
            int resolved = this.resolveCurrentSourceIndex(this.resolveRenderPositionMs());
            if (resolved >= 0) {
               anchorSourceIndex = resolved;
            }
         }

         if (anchorSourceIndex < 0) {
            return 0;
         } else {
            int bestIndex = -1;
            int bestDistance = Integer.MAX_VALUE;

            for(int i = 0; i < this.translationSourceByIndex.length; ++i) {
               int distance = Math.abs(this.translationSourceByIndex[i] - anchorSourceIndex);
               if (distance < bestDistance) {
                  bestDistance = distance;
                  bestIndex = i;
                  if (distance == 0) {
                     break;
                  }
               }
            }

            return bestIndex >= 0 ? bestIndex : 0;
         }
      }
   }

   private void cancelTranslationToggleAnimator() {
      if (this.translationToggleAnimator != null) {
         try {
            this.translationToggleAnimator.cancel();
         } catch (Throwable var2) {
         }

         this.translationToggleAnimator = null;
         ++this.translationToggleToken;
      }
   }

   private void recycleRowHoldersToPool() {
      // A cancelled hidden build owns rows in a detached staging container, not necessarily
      // trackContainer. Detach BOTH owners before pooling; resetting the visible container
      // later cannot release staging children and would make the next addView() crash.
      // Bulk removal avoids per-row parent scans and avoids invalidating attached rows while
      // resetting their presentation state. All main/translation rows are still reused.
      this.trackContainer.removeAllViews();
      if(this.rowBuildContainer!=null&&this.rowBuildContainer!=this.trackContainer){
         this.rowBuildContainer.removeAllViews();
      }
      this.rowBuildContainer=null;
      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         holder.row.setPresentationTransform(0.0F, 1.0F);
         holder.row.setTranslationY(0.0F);
         holder.row.setKaraokeGlyphPresentationPx(0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
         holder.row.setAlpha(1.0F);
         holder.row.setVisibility(VISIBLE);
         holder.row.setPressedFeedbackProgress(0.0F);
         if (holder.translation) {
            this.translationRowPool.add(holder.row);
         } else {
            this.mainRowPool.add(holder.row);
         }
      }

   }

   @NonNull
   private CharRowFrame obtainRowFrame(boolean translation) {
      ArrayList<CharRowFrame> pool = translation ? this.translationRowPool : this.mainRowPool;
      if (!pool.isEmpty()) {
         CharRowFrame rowFrame = (CharRowFrame)pool.remove(pool.size() - 1);
         rowFrame.setBlurBoundsOverflowPx(this.rowBlurBoundsOverflowPx);
         rowFrame.setPressedContentSinkPx(this.touchPressRowSinkPx);
         return rowFrame;
      } else {
         float textSizePx = translation ? this.translationCharTextPx : this.charTextPx;
         float weightPx = translation ? this.translationWeightStrengthPx : this.mainWeightStrengthPx;
         CharRowFrame rowFrame = new CharRowFrame(this.getContext(), textSizePx, weightPx, this.lyricsTypeface, this.glyphEdgePaddingPx, this.introPrepDotRestBlurPx, this.blurRadiusQuantizePx);
         rowFrame.setBlurBoundsOverflowPx(this.rowBlurBoundsOverflowPx);
         rowFrame.setPressedContentSinkPx(this.touchPressRowSinkPx);
         return rowFrame;
      }
   }

   private void refreshRowColors() {
      this.clearCachedKaraokeHighlightState();
      boolean rainbowOn = this.monetRainbowEnabled && this.monetRainbowPalette != null && this.monetRainbowPalette.length > 0;
      // Rainbow lyrics replace the dimmed translation with the same full-strength colours as the
      // main line, otherwise the translated text looks white and never follows the hue changes.
      float translationAlpha = rainbowOn ? 1.0F : TRANSLATION_ALPHA;
      int activeMainColor = this.withColorAlpha(this.activeTextColor, 1.0F);
      int activeTranslationColor = this.withColorAlpha(this.activeTextColor, translationAlpha);
      int inactiveMainColor = this.withColorAlpha(this.pendingBaseColor(), 1.0F);
      int inactiveTranslationColor = this.withColorAlpha(this.pendingBaseColor(), translationAlpha);
      boolean useHdrHighlight = this.shouldUseHdrHighlightColors();
      boolean allowBlur = !this.disableBlurForCurrentContent && this.lyricsDepthBlurEnabled && !this.forceDisableRowBlur && !this.manualScrollNoBlur && !this.progressScrubbingActive;
      long renderPositionMs = this.resolveRenderPositionMs();
      CollapsedKaraokeSpan collapsedSpan = this.resolveCollapsedKaraokeSpan(renderPositionMs);

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         boolean active = holder.sourceIndex == this.visualSourceIndex;
         float hdrProgress = useHdrHighlight ? this.resolveSourceHdrHighlightProgress(holder.sourceIndex) : 0.0F;
         float blurRadiusPx = this.resolveRowBlurRadiusPx(holder, allowBlur, collapsedSpan);
         boolean sung = holder.sourceIndex <= this.visualSourceIndex;
         // Waiting lines after the one being sung use the opposite of the active line's
         // unscanned suffix colour: white on the dark stage, sky-blue on the light paper.
         boolean waitingRow = rainbowOn && holder.sourceIndex > this.visualSourceIndex;
         // A held final note can keep sweeping after the next line takes the centre. Keep the
         // outgoing row's rainbow palette alive until its real motion end instead of wiping
         // the last characters back to plain ink at the scroll handoff.
         boolean trailingRainbow = rainbowOn && !active && holder.sourceIndex < this.visualSourceIndex
               && this.resolveKaraokeSourceMotionEndMs(holder.sourceIndex) > renderPositionMs;
         // In the fixed-centre rainbow rail every finished line above the active one keeps its
         // palette colours (both per-character and per-line modes). Waiting lines stay plain ink.
         boolean rainbowRow = rainbowOn && (this.usesFixedCenterRainbowRail()
               ? (active || holder.sourceIndex <= this.visualSourceIndex)
               : (active || trailingRainbow));
         boolean hdrOn = useHdrHighlight && hdrProgress > 0.001F && !this.duoToneLyrics;
         if (holder.translation) {
            // The active translation follows the main line's hue: one shared hue per line in
            // line mode, and the same per-character hues as the main lyric in per-char mode.
            int rainbowStart = rainbowRow && rainbowOn
                  ? this.monetRowRainbowStart(holder.sourceIndex, holder.lineCodePointStart, true)
                  : -1;
            int[] rainbowPaletteIndices = null;
            if (rainbowStart >= 0 && this.monetRainbowPerChar) {
               int rowVisibleCount = holder.row.getVisibleCodePointCount();
               int paletteLength = this.monetRainbowPalette != null ? this.monetRainbowPalette.length : 0;
               if (holder.translationRainbowPaletteIndices == null
                     || holder.translationRainbowPaletteLength != paletteLength
                     || holder.translationRainbowBase != this.monetRainbowBase
                     || holder.translationRainbowSourceIndex != holder.sourceIndex
                     || holder.translationRainbowLineStart != holder.lineCodePointStart
                     || holder.translationRainbowVisibleCount != rowVisibleCount) {
                  holder.translationRainbowPaletteIndices = this.monetTranslationRainbowPaletteIndices(
                        holder.sourceIndex, holder.lineCodePointStart, rowVisibleCount);
                  holder.translationRainbowPaletteLength = paletteLength;
                  holder.translationRainbowBase = this.monetRainbowBase;
                  holder.translationRainbowSourceIndex = holder.sourceIndex;
                  holder.translationRainbowLineStart = holder.lineCodePointStart;
                  holder.translationRainbowVisibleCount = rowVisibleCount;
               }
               rainbowPaletteIndices = holder.translationRainbowPaletteIndices;
            }
            holder.row.setRowRainbow(rainbowStart >= 0 ? this.monetRainbowPalette : null, rainbowStart,
                  this.monetRainbowPerChar, rainbowPaletteIndices);
            int translationColor;
            if (rainbowOn) {
               translationColor = waitingRow
                     ? this.withColorAlpha(this.monetRainbowWaitingRowColor(), translationAlpha)
                     : this.withColorAlpha(MONET_RAINBOW_FINISHED_COLOR, translationAlpha);
            } else {
               translationColor = sung ? activeTranslationColor : inactiveTranslationColor;
            }
            long activeTranslationHdrColor = useHdrHighlight ? this.hdrHighlightTextColor(translationAlpha, hdrProgress, this.hdrWhiteRatio) : 0L;
            holder.row.setRowVisualState(active, translationColor, translationColor, activeTranslationHdrColor, hdrOn, blurRadiusPx);
         } else {
            // Active, trailing and — in the fixed-centre rail — finished lines carry rainbow
            // hues; waiting lines use the plain waiting ink instead of full-colour lyrics.
            int rainbowStart = rainbowRow ? this.monetRowRainbowStart(holder.sourceIndex, holder.lineCodePointStart, false) : -1;
            holder.row.setRowRainbow(rainbowStart >= 0 ? this.monetRainbowPalette : null, rainbowStart, this.monetRainbowPerChar);
            int rowMainColor;
            if (rainbowOn) {
               rowMainColor = waitingRow ? this.monetRainbowWaitingRowColor() : MONET_RAINBOW_FINISHED_COLOR;
            } else {
               rowMainColor = sung ? activeMainColor : inactiveMainColor;
            }
            long activeMainHdrColor = useHdrHighlight ? this.hdrHighlightTextColor(1.0F, hdrProgress, this.hdrWhiteRatio) : 0L;
            holder.row.setRowVisualState(active, rowMainColor, rowMainColor, activeMainHdrColor, hdrOn, blurRadiusPx);
         }
      }

      this.refreshActiveKaraokeHighlight(renderPositionMs);
   }

   private void refreshRowAlphaState(long renderPositionMs) {
      // While browsing the highlight still moves; any geometry change keeps the line in the
      // middle of the view where it is instead of moving the lines under the finger.
      if (this.manualScrollActive) {
         this.applyFocusDrivenGeometry(true, this.resolveBrowseAnchorSourceIndex(), false);
      } else {
         this.applyFocusDrivenGeometry(false, -1, false);
      }
      // 聚焦放大已经和几何解耦（几何恒定），所以这里必须每帧单独把 transform 缩放推下去，
      // 否则 4% 的放大只会在几何重建的那一帧跳一次。
      this.refreshRowContentPresentationScale();
      CollapsedKaraokeSpan collapsedSpan = this.resolveCollapsedKaraokeSpan(renderPositionMs);
      if (this.shouldRefreshRowBlurStateOnFrame(collapsedSpan)) {
         this.refreshRowBlurState(collapsedSpan);
      }

      this.refreshActiveKaraokeHighlight(renderPositionMs);

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         // A row away from the viewport is hidden whatever its alpha: its state waits until it
         // comes back (applyRowRenderState).
         if (this.isRowNearRenderViewport(holder)) {
            this.refreshRowBaseState(holder, i, renderPositionMs, collapsedSpan);
         }

         this.applyRowRenderState(holder);
      }

   }

   private void refreshRowBaseState(@NonNull RowHolder holder, int holderIndex, long renderPositionMs, @Nullable CollapsedKaraokeSpan collapsedSpan) {
      float sourceAlpha = this.resolveSourceAlpha(holder.sourceIndex, renderPositionMs, collapsedSpan);
      if (holder.prepCountdown && !holder.translation) {
         // 预排行的登场由"行高从 0 长出来"改成"淡入"：行高几何必须恒定，否则展开过程
         // 每帧取整都会把下面每一句推 1px，整块文字就被推得抖。
         sourceAlpha *= this.resolvePrepRevealProgress(holder.sourceIndex, holder.prepTargetTimeMs, renderPositionMs);
         sourceAlpha *= this.resolvePrepRowVisibilityAlpha(holder.sourceIndex, holder.prepTargetTimeMs, renderPositionMs);
      }

      if (holder.translation) {
         sourceAlpha *= this.resolveTranslationRowProgressByHolderIndex(holderIndex);
      }

      float passedProgress = this.resolvePassedSourceVisualProgress(holder.sourceIndex);
      if (passedProgress > 0.0F) {
         sourceAlpha *= 1.0F - passedProgress;
      }

      holder.baseAlphaWithoutEdgeFade = this.clampAlpha(sourceAlpha);
      this.refreshRowHdrHighlightState(holder, this.shouldUseHdrHighlightColors());
      holder.baseStateStale = false;
   }

   private void refreshRowEdgeFadeState() {
      for(int i = 0; i < this.rowHolders.size(); ++i) {
         this.refreshRowEdgeFadeState((RowHolder)this.rowHolders.get(i));
      }

   }

   private void refreshRowEdgeFadeState(@NonNull RowHolder holder) {
      this.applyRowRenderState(holder);
   }

   private void applyRowRenderState(@NonNull RowHolder holder) {
      if (!this.isRowNearRenderViewport(holder)) {
         holder.baseStateStale = true;
         if (holder.row.getVisibility() != INVISIBLE) {
            holder.row.setVisibility(INVISIBLE);
         }

         return;
      }

      if (holder.baseStateStale) {
         // Back near the viewport on a move (a lag step, a scroll) before the next full refresh.
         long renderPositionMs = this.resolveRenderPositionMs();
         this.refreshRowBaseState(holder, this.rowHolders.indexOf(holder), renderPositionMs, this.resolveCollapsedKaraokeSpan(renderPositionMs));
      }

      // 边缘渐隐的 alpha 在滚动时是连续变化的，每帧都会变一点点。逐帧 setAlpha 会让整行
      // （带模糊的还要重做一次模糊）每帧重新合成一次，老机型在这里掉帧。量化到 1/32 台阶：
      // 几十像素高的渐隐区里，1/32 的 alpha 差肉眼看不出来，但合成次数少掉一个数量级。
      float rowAlpha = Math.round(holder.baseAlphaWithoutEdgeFade * this.resolveRowEdgeFadeAlpha(holder) * 32.0F) / 32.0F;
      // 可见性带迟滞：熄灭按 0.003，重新亮起要过 0.02。否则一行正好卡在视口边界时，
      // alpha 在阈值上下抖，每帧 INVISIBLE↔VISIBLE 切换一次，每次切换都要整块 requestLayout。
      float visibilityEpsilon = holder.rowVisibleHysteresis
            ? ROW_RENDER_ALPHA_EPSILON
            : ROW_RENDER_VISIBILITY_ENTER_ALPHA;
      if (!(rowAlpha > visibilityEpsilon)) {
         if (holder.row.getVisibility() != INVISIBLE) {
            holder.row.setVisibility(INVISIBLE);
            holder.rowVisibleHysteresis = false;
         }

         return;
      }

      holder.rowVisibleHysteresis = true;
      if (holder.row.getVisibility() != VISIBLE) {
         holder.row.setVisibility(VISIBLE);
      }

      if (Math.abs(holder.row.getAlpha() - rowAlpha) > ROW_RENDER_ALPHA_EPSILON) {
         holder.row.setAlpha(rowAlpha);
      }
   }

   private void refreshRowHdrHighlightState(@NonNull RowHolder holder, boolean useHdrHighlight) {
      if (!useHdrHighlight) {
         holder.row.setRowHdrVisualState(false, 0L);
         return;
      }

      float hdrProgress = this.resolveSourceHdrHighlightProgress(holder.sourceIndex);
      if (hdrProgress <= 0.001F) {
         holder.row.setRowHdrVisualState(false, 0L);
         return;
      }

      float alphaRatio = holder.translation ? 0.7F : 1.0F;
      holder.row.setRowHdrVisualState(true, this.hdrHighlightTextColor(alphaRatio, hdrProgress, this.hdrWhiteRatio));
   }

   private float resolveRowEdgeFadeAlpha(@NonNull RowHolder holder) {
      int viewportTop = this.getPaddingTop();
      int viewportBottom = this.getHeight() - this.getPaddingBottom();
      if (viewportBottom <= viewportTop) {
         return 1.0F;
      } else {
         float trackY = (float)this.trackContainer.getTop() + this.trackContainer.getTranslationY();
         float rowTop = trackY + (float)holder.top + holder.row.getTranslationY();
         float rowBottom = trackY + (float)holder.bottom + holder.row.getTranslationY();
         if (rowBottom <= (float)viewportTop || rowTop >= (float)viewportBottom) {
            return 0.0F;
         } else {
            float rowCenter = (rowTop + rowBottom) * 0.5F;
            float alpha = 1.0F;
            // Centred, passed lines reach the top edge too: it fades as softly as the bottom.
            float fadeTopPx = this.usesCenterAnchorRail() ? this.edgeFadeBottomPx : this.edgeFadeTopPx;
            if (fadeTopPx > 1.0F && rowCenter < (float)viewportTop + fadeTopPx) {
               alpha *= this.clampAlpha((rowCenter - (float)viewportTop) / fadeTopPx);
            }

            if (this.edgeFadeBottomPx > 1.0F && rowCenter > (float)viewportBottom - this.edgeFadeBottomPx) {
               alpha *= this.clampAlpha(((float)viewportBottom - rowCenter) / this.edgeFadeBottomPx);
            }

            return this.clampAlpha(alpha);
         }
      }
   }

   private boolean isRowNearRenderViewport(@NonNull RowHolder holder) {
      int viewportTop = this.getPaddingTop();
      int viewportBottom = this.getHeight() - this.getPaddingBottom();
      if (viewportBottom <= viewportTop) {
         return true;
      }

      float rowUnitPx = (float)Math.max(1, Math.max(this.rowHeightPx, this.translationRowHeightPx));
      float extraPx = Math.max(this.blurViewportExtraPx, rowUnitPx * ROW_RENDER_VIEWPORT_EXTRA_ROWS);
      float trackY = (float)this.trackContainer.getTop() + this.trackContainer.getTranslationY();
      float rowTop = trackY + (float)holder.top + holder.row.getTranslationY();
      float rowBottom = trackY + (float)holder.bottom + holder.row.getTranslationY();
      return rowBottom >= (float)viewportTop - extraPx && rowTop <= (float)viewportBottom + extraPx;
   }

   /** 滚动/换行过渡期间模糊被冻结，需要在过渡结束后补刷一次。 */
   private boolean rowBlurRefreshPending;

   private boolean shouldRefreshRowBlurStateOnFrame(@Nullable CollapsedKaraokeSpan collapsedSpan) {
      if (!this.disableBlurForCurrentContent && this.lyricsDepthBlurEnabled && !this.forceDisableRowBlur && !this.progressScrubbingActive && !this.manualScrollNoBlur) {
         // 滚动动画/换行过渡期间不再逐帧刷模糊。老机型上每刷一次就要给行重新挂 RenderEffect
         // 或重设 BlurMaskFilter，并按新半径把整行重新栅格化一遍——920ms 的滚动里每帧都做，
         // 帧预算就在这里耗光，画面看起来就是抖。过渡期间冻结，结束时补一次。
         boolean transitioning = this.sourceAlphaTransitionActive
               || (this.trackAnimator != null && this.trackAnimator.isRunning());
         if (transitioning) {
            this.rowBlurRefreshPending = true;
            return false;
         }
         if (this.rowBlurRefreshPending) {
            this.rowBlurRefreshPending = false;
            return true;
         }
         if (collapsedSpan != null) {
            return true;
         } else {
            return this.translationToggleAnimator != null;
         }
      } else {
         this.rowBlurRefreshPending = false;
         return false;
      }
   }

   private void refreshRowBlurState() {
      this.refreshRowBlurState(this.resolveCollapsedKaraokeSpan(this.resolveRenderPositionMs()));
   }

   private void refreshRowBlurState(@Nullable CollapsedKaraokeSpan collapsedSpan) {
      boolean allowBlur = !this.disableBlurForCurrentContent && this.lyricsDepthBlurEnabled && !this.forceDisableRowBlur && !this.manualScrollNoBlur && !this.progressScrubbingActive;

      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         holder.row.setRowBlurRadiusPx(this.resolveRowBlurRadiusPx(holder, allowBlur, collapsedSpan));
      }

   }

   private void refreshActiveKaraokeHighlight(long renderPositionMs) {
      if (this.activeSourceIndex >= 0 && this.activeSourceIndex < this.karaokeFinalizedMotionEndMs.length) {
         // Re-entering this line (including after a seek) must let its trailing completion
         // run again once it hands the centre to the next line.
         this.karaokeFinalizedMotionEndMs[this.activeSourceIndex] = Long.MIN_VALUE;
      }
      this.refreshKaraokeHighlightForSource(this.activeSourceIndex, renderPositionMs);
      int finishingSourceIndex = this.resolveFinishingKaraokeSourceIndex(renderPositionMs);
      int firstTrailing = Math.max(0, this.activeSourceIndex - KARAOKE_GLYPH_LIFT_TRAILING_SOURCE_WINDOW);
      for(int sourceIndex = this.activeSourceIndex - 1; sourceIndex >= firstTrailing; --sourceIndex) {
         if (!this.isKaraokeSource(sourceIndex)) {
            continue;
         }
         long motionEndMs = this.resolveKaraokeSourceMotionEndMs(sourceIndex);
         if (motionEndMs > renderPositionMs) {
            // Real playback time, never accelerated: a long note keeps its full recorded
            // duration even while the following line has already started.
            if (sourceIndex < this.karaokeFinalizedMotionEndMs.length) {
               this.karaokeFinalizedMotionEndMs[sourceIndex] = Long.MIN_VALUE;
            }
            this.refreshKaraokeHighlightForSource(sourceIndex, renderPositionMs);
         } else if (motionEndMs != Long.MIN_VALUE
               && sourceIndex < this.karaokeFinalizedMotionEndMs.length
               && this.karaokeFinalizedMotionEndMs[sourceIndex] != motionEndMs) {
            // The frame between motionEnd - 1 and motionEnd can be skipped by the display
            // clock. Bake the completed state once at motionEnd instead of leaving the last
            // glyphs stuck in the pending colour after the held note has finished.
            this.refreshKaraokeHighlightForSource(sourceIndex, motionEndMs + 1L);
            this.karaokeFinalizedMotionEndMs[sourceIndex] = motionEndMs;
         }
      }

      this.refreshCollapsedKaraokeSpanHighlights(renderPositionMs, finishingSourceIndex);
      this.refreshTrailingKaraokeGlyphLifts(renderPositionMs, finishingSourceIndex);
   }

   private void refreshTrailingKaraokeGlyphLifts(long renderPositionMs, int finishingSourceIndex) {
      if (this.activeSourceIndex <= 0) {
         return;
      }

      int firstSourceIndex = Math.max(0, this.activeSourceIndex - KARAOKE_GLYPH_LIFT_TRAILING_SOURCE_WINDOW);
      for(int sourceIndex = this.activeSourceIndex - 1; sourceIndex >= firstSourceIndex; --sourceIndex) {
         if (sourceIndex != finishingSourceIndex && this.hasSourceKaraokeGlyphLiftFrame(sourceIndex, renderPositionMs)) {
            this.refreshKaraokeHighlightForSource(sourceIndex, renderPositionMs);
         }
      }
   }

   private void refreshCollapsedKaraokeSpanHighlights(long renderPositionMs, int finishingSourceIndex) {
      CollapsedKaraokeSpan span = this.resolveCollapsedKaraokeSpan(renderPositionMs);
      if (span == null) {
         return;
      }

      for(int sourceIndex = span.anchorIndex; sourceIndex <= span.lastSkippedIndex; ++sourceIndex) {
         if (sourceIndex != this.activeSourceIndex && sourceIndex != finishingSourceIndex) {
            this.refreshKaraokeHighlightForSource(sourceIndex, renderPositionMs);
         }
      }
   }

   private void refreshKaraokeHighlightForSource(int sourceIndex, long renderPositionMs) {
      this.refreshKaraokeHighlightForSource(sourceIndex, renderPositionMs, renderPositionMs);
   }

   private void refreshKaraokeHighlightForSource(int sourceIndex, long highlightPositionMs, long liftPositionMs) {
      // The next line is activated up to one scroll animation before its own timestamp; while it
      // is still a waiting row its text must keep the sky-blue waiting colour rather than being
      // overwritten with the active line's glyph colours.
      if (this.monetRainbowEnabled && sourceIndex > this.visualSourceIndex) {
         return;
      }
      if (!this.timedLines.isEmpty() && sourceIndex >= 0 && sourceIndex < this.timedLines.size() && sourceIndex < this.sourceGroups.size()) {
         TimedLine activeLine = (TimedLine)this.timedLines.get(sourceIndex);
         if (!activeLine.prepCountdown) {
            KaraokeTimeline mainTimeline = activeLine.karaokeTimeline;
            KaraokeTimeline translationTimeline = sourceIndex < this.timedTranslationTimelines.size() ? (KaraokeTimeline)this.timedTranslationTimelines.get(sourceIndex) : null;
            if (mainTimeline != null || translationTimeline != null) {
               SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
               boolean useHdrHighlight = this.shouldUseHdrHighlightColors();
               float hdrProgress = useHdrHighlight ? this.resolveSourceHdrHighlightProgress(sourceIndex) : 0.0F;
               boolean useSourceHdrHighlight = useHdrHighlight && hdrProgress > 0.001F;
               if (mainTimeline != null) {
                  if (this.monetRainbowEnabled) {
                     // Rainbow: unscanned text keeps one plain waiting colour (pure white),
                     // while scanned text takes the palette hue in applyKaraokeTimelineToRows.
                     int activeColor = MONET_RAINBOW_FINISHED_COLOR;
                     int pendingColor = this.monetRainbowActiveWaitingColor();
                     this.applyKaraokeTimelineToRows(group.firstMainRowIndex, group.mainRowCount, false, mainTimeline, highlightPositionMs, liftPositionMs, activeColor, pendingColor, useSourceHdrHighlight, this.hdrHighlightTextColor(1.0F, hdrProgress, this.hdrWhiteRatio), this.hdrHighlightTextColor(MONET_RAINBOW_STANDBY_ALPHA, hdrProgress, 1.0F));
                  } else {
                     int activeColor = this.withColorAlpha(this.activeTextColor, 1.0F);
                     int pendingColor = this.withColorAlpha(this.pendingBaseColor(), this.karaokeStandbyAlpha);
                     this.applyKaraokeTimelineToRows(group.firstMainRowIndex, group.mainRowCount, false, mainTimeline, highlightPositionMs, liftPositionMs, activeColor, pendingColor, useSourceHdrHighlight, this.hdrHighlightTextColor(1.0F, hdrProgress, this.hdrWhiteRatio), this.hdrHighlightTextColor(this.karaokeStandbyAlpha, hdrProgress, 1.0F));
                  }
               }

               if (this.translationVisible && translationTimeline != null && group.firstTranslationRowIndex >= 0 && group.translationRowCount > 0) {
                  if (this.monetRainbowEnabled) {
                     int activeColor = this.withColorAlpha(MONET_RAINBOW_FINISHED_COLOR, 1.0F);
                     int pendingColor = this.withColorAlpha(this.monetRainbowActiveWaitingColor(), 1.0F);
                     this.applyKaraokeTimelineToRows(group.firstTranslationRowIndex, group.translationRowCount, true, translationTimeline, highlightPositionMs, liftPositionMs, activeColor, pendingColor, useSourceHdrHighlight, this.hdrHighlightTextColor(1.0F, hdrProgress, this.hdrWhiteRatio), this.hdrHighlightTextColor(1.0F, hdrProgress, 1.0F));
                  } else {
                     float translationAlpha = TRANSLATION_ALPHA;
                     float pendingTranslationAlpha = this.karaokeStandbyAlpha * translationAlpha;
                     int activeColor = this.withColorAlpha(this.activeTextColor, translationAlpha);
                     int pendingColor = this.withColorAlpha(this.pendingBaseColor(), pendingTranslationAlpha);
                     this.applyKaraokeTimelineToRows(group.firstTranslationRowIndex, group.translationRowCount, true, translationTimeline, highlightPositionMs, liftPositionMs, activeColor, pendingColor, useSourceHdrHighlight, this.hdrHighlightTextColor(translationAlpha, hdrProgress, this.hdrWhiteRatio), this.hdrHighlightTextColor(pendingTranslationAlpha, hdrProgress, 1.0F));
                  }
               }

            }
         }
      }
   }

   private void applyKaraokeTimelineToRows(int firstRowIndex, int rowCount, boolean translation, @NonNull KaraokeTimeline timeline, long highlightPositionMs, long liftPositionMs, int revealedColor, int pendingColor, boolean useHdrHighlight, long revealedHdrColor, long pendingHdrColor) {
      if (rowCount > 0) {
         int tokenCount = Math.min(timeline.tokenTimeMs.length, timeline.tokenEndCodePoint.length);
         if (tokenCount > 0) {
            for(int rowIndex = 0; rowIndex < rowCount; ++rowIndex) {
               int holderIndex = firstRowIndex + rowIndex;
               if (holderIndex >= 0 && holderIndex < this.rowHolders.size()) {
                  RowHolder holder = (RowHolder)this.rowHolders.get(holderIndex);
                  if (!holder.prepCountdown && holder.translation == translation && holder.lineCodePointCount > 0) {
                     boolean allowBackstepStabilization = this.playbackRunning && !this.progressScrubbingActive;
                     holder.row.setKaraokeHighlight(timeline, holder.lineCodePointStart, holder.lineCodePointCount, highlightPositionMs, liftPositionMs, revealedColor, pendingColor, useHdrHighlight, revealedHdrColor, pendingHdrColor, 0.0F, allowBackstepStabilization);
                  }
               }
            }

         }
      }
   }

   private void clearCachedKaraokeHighlightState() {
   }

   private float resolveSourceAlpha(int sourceIndex, long renderPositionMs) {
      return this.resolveSourceAlpha(sourceIndex, renderPositionMs, this.resolveCollapsedKaraokeSpan(renderPositionMs));
   }

   private float resolveSourceAlpha(int sourceIndex, long renderPositionMs, @Nullable CollapsedKaraokeSpan collapsedSpan) {
      if (sourceIndex < 0) {
         return NON_TARGET_ALPHA;
      } else {
         if (this.sourceAlphaTransitionActive) {
            if (sourceIndex == this.sourceAlphaTransitionFrom) {
               float outgoingEndAlpha = this.resolveStandbySourceAlpha(sourceIndex);
               if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size() && ((SourceGroup)this.sourceGroups.get(sourceIndex)).prepCountdown) {
                  outgoingEndAlpha = 0.0F;
               }

               float outgoingProgress = this.clampAlpha(this.sourceAlphaTransitionProgress / 0.62F);
               return this.lerpAlpha(this.sourceAlphaTransitionOutgoingStart, outgoingEndAlpha, outgoingProgress);
            }

            if (sourceIndex == this.sourceAlphaTransitionTo) {
               return this.lerpAlpha(this.sourceAlphaTransitionIncomingStart, 1.0F, this.sourceAlphaTransitionProgress);
            }

            float collapsedAlpha = this.resolveCollapsedKaraokeSourceAlpha(sourceIndex, renderPositionMs, collapsedSpan);
            if (!Float.isNaN(collapsedAlpha)) {
               return collapsedAlpha;
            }
         }

         if (sourceIndex == this.visualSourceIndex) {
            return 1.0F;
         } else if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size() && ((SourceGroup)this.sourceGroups.get(sourceIndex)).prepCountdown) {
            return 0.0F;
         } else {
            float alpha = this.resolveStandbySourceAlpha(sourceIndex);
            float collapsedAlpha = this.resolveCollapsedKaraokeSourceAlpha(sourceIndex, renderPositionMs, collapsedSpan);
            if (!Float.isNaN(collapsedAlpha)) {
               alpha = Math.max(alpha, collapsedAlpha);
            }

            int nextIndex = this.visualSourceIndex + 1;
            if (sourceIndex == nextIndex) {
               alpha = Math.max(alpha, this.resolvePreparedNextAlpha(renderPositionMs));
            }

            return this.clampAlpha(alpha);
         }
      }
   }

   private float resolveCollapsedKaraokeSourceAlpha(int sourceIndex, long renderPositionMs, @Nullable CollapsedKaraokeSpan span) {
      if (span == null || sourceIndex <= span.anchorIndex || sourceIndex > span.lastSkippedIndex || sourceIndex >= this.sourceGroups.size()) {
         return Float.NaN;
      }

      SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
      if (group.prepCountdown || group.timeMs < 0L) {
         return Float.NaN;
      }

      long sourceTimeMs = group.timeMs;
      if (renderPositionMs >= sourceTimeMs) {
         return 1.0F;
      }

      int previousIndex = sourceIndex - 1;
      long previousTimeMs = previousIndex >= 0 && previousIndex < this.sourceGroups.size() ? ((SourceGroup)this.sourceGroups.get(previousIndex)).timeMs : Long.MIN_VALUE;
      long advanceMs = this.resolveKaraokeScrollAdvanceMs(previousIndex, sourceIndex);
      long fadeStartMs = sourceTimeMs - Math.max(1L, advanceMs);
      if (previousTimeMs >= 0L) {
         fadeStartMs = Math.max(previousTimeMs, fadeStartMs);
      }

      float standbyAlpha = this.monetRainbowEnabled ? MONET_RAINBOW_STANDBY_ALPHA : this.karaokeStandbyAlpha;
      if (renderPositionMs <= fadeStartMs) {
         return standbyAlpha;
      }

      float progress = this.clampAlpha((float)(renderPositionMs - fadeStartMs) / (float)Math.max(1L, sourceTimeMs - fadeStartMs));
      return this.lerpAlpha(standbyAlpha, 1.0F, progress);
   }

   private float resolveSourceHdrHighlightProgress(int sourceIndex) {
      if (!this.shouldUseHdrHighlightColors() || sourceIndex < 0) {
         return 0.0F;
      }

      if (this.sourceAlphaTransitionActive) {
         if (sourceIndex == this.sourceAlphaTransitionFrom) {
            return 1.0F - this.clampAlpha(this.sourceAlphaTransitionProgress / 0.62F);
         }

         if (sourceIndex == this.sourceAlphaTransitionTo) {
            return this.clampAlpha(this.sourceAlphaTransitionProgress);
         }

         return 0.0F;
      }

      return sourceIndex == this.visualSourceIndex ? 1.0F : 0.0F;
   }

   /**
    * How far a line above the current one has gone (alpha and scale): the line just passed goes
    * with the scroll, and every passed line stays gone afterwards. Before, a passed line came back
    * at the end of the transition; on a phone it was off screen by then, on a tall Pad lyrics
    * column it visibly reappeared. Browsing (manual scroll, scrubbing) shows every line.
    */
   private float resolvePassedSourceVisualProgress(int sourceIndex) {
      if (this.usesCenterAnchorRail()) {
         // Centred: passed lines stay, as the lines ahead do.
         return 0.0F;
      }
      float hidden = this.resolvePassedSourceHiddenProgress(sourceIndex);
      // Browsing (a manual scroll or scrubbing) brings passed lines back, and they leave again
      // once the lyrics resume following the song, both eased (see syncPassedReveal).
      return hidden * (1.0F - this.passedRevealProgress);
   }

   /**
    * Browsing shows every line: passed lines come back over PASSED_REVEAL_IN_MS when a manual
    * scroll or scrubbing starts, and go again over PASSED_REVEAL_OUT_MS when it ends.
    */
   private void syncPassedReveal() {
      float target = this.manualScrollActive || this.progressScrubbingActive ? 1.0F : 0.0F;
      if (Math.abs(this.passedRevealTarget - target) < 0.001F) {
         return;
      }
      this.passedRevealTarget = target;
      if (this.passedRevealAnimator != null) {
         this.passedRevealAnimator.cancel();
      }
      float distance = Math.abs(target - this.passedRevealProgress);
      if (distance < 0.001F || !this.isAttachedToWindow()) {
         this.passedRevealProgress = target;
         this.refreshPassedRowsForReveal();
         return;
      }
      final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(this.passedRevealProgress, target);
      long fullMs = target > 0.5F ? PASSED_REVEAL_IN_MS : PASSED_REVEAL_OUT_MS;
      animator.setDuration(Math.max(80L, Math.round((float)fullMs * distance)));
      animator.setInterpolator(new android.view.animation.PathInterpolator(0.25F, 0.1F, 0.25F, 1.0F));
      animator.addUpdateListener((a) -> {
         if (this.passedRevealAnimator != animator) {
            return;
         }
         this.passedRevealProgress = (Float)a.getAnimatedValue();
         this.refreshPassedRowsForReveal();
      });
      this.passedRevealAnimator = animator;
      animator.start();
   }

   private void refreshPassedRowsForReveal() {
      this.refreshRowAlphaState(this.resolveRenderPositionMs());
      this.refreshRowContentPresentationScale();
      this.invalidate();
   }

   private float resolvePassedSourceHiddenProgress(int sourceIndex) {
      if (sourceIndex < 0) {
         return 0.0F;
      }

      if (this.sourceAlphaTransitionActive) {
         int passedSourceIndex = this.resolvePassedSourceIndexForTarget(this.sourceAlphaTransitionTo);
         if (sourceIndex == passedSourceIndex) {
            return this.trackScrollInterpolator.getInterpolation(this.clampAlpha(this.sourceAlphaTransitionProgress));
         }

         return passedSourceIndex >= 0 && sourceIndex < passedSourceIndex ? 1.0F : 0.0F;
      }

      return this.visualSourceIndex >= 0 && sourceIndex < this.visualSourceIndex ? 1.0F : 0.0F;
   }

   private static final long PASSED_REVEAL_IN_MS = 300L;
   private static final long PASSED_REVEAL_OUT_MS = 420L;
   /** 1 while browsing: passed lines shown; 0 following the song: passed lines gone. */
   private float passedRevealProgress;
   private float passedRevealTarget;
   @Nullable
   private ValueAnimator passedRevealAnimator;

   private int resolvePassedSourceIndexForTarget(int targetSourceIndex) {
      int passedSourceIndex = targetSourceIndex - 1;
      return passedSourceIndex >= 0 && passedSourceIndex < this.sourceGroups.size() ? passedSourceIndex : -1;
   }

   private float resolvePrepRowVisibilityAlpha(int sourceIndex, long targetTimeMs, long renderPositionMs) {
      long startMs = this.resolvePrepCountdownStartMs(sourceIndex, targetTimeMs);
      if (startMs < 0L) {
         return 1.0F;
      } else if (renderPositionMs >= targetTimeMs) {
         return 0.0F;
      } else {
         long totalDurationMs = Math.max(1L, targetTimeMs - startMs);
         long finalWindowMs = Math.min(1600L, Math.max(900L, totalDurationMs / 3L));
         long vanishLeadMs = Math.max(260L, finalWindowMs / 3L);
         long vanishStartMs = targetTimeMs - vanishLeadMs;
         return renderPositionMs <= vanishStartMs ? 1.0F : 1.0F - this.clampAlpha((float)(renderPositionMs - vanishStartMs) / (float)Math.max(1L, targetTimeMs - vanishStartMs));
      }
   }

   private float resolvePreparedNextAlpha(long renderPositionMs) {
      // Never brighten the upcoming row before its timestamp. The scroll pre-roll moves it into
      // place while it keeps the waiting colour, then the line switches exactly on the stamp.
      return NON_TARGET_ALPHA;
   }

   private float resolveStandbySourceAlpha(int sourceIndex) {
      float standbyAlpha = this.monetRainbowEnabled ? MONET_RAINBOW_STANDBY_ALPHA : this.karaokeStandbyAlpha;
      float base = this.isKaraokeSource(sourceIndex) ? standbyAlpha : NON_TARGET_ALPHA;
      return base * this.resolveDistanceAlphaFactor(sourceIndex);
   }

   /**
    * Lines further from the one being sung are fainter: the next line keeps the standby alpha,
    * every line beyond it a step less, down to a floor. The distance is measured from where the
    * scroll is (between the two lines mid-transition), so nothing steps when the line changes;
    * browsing the lyrics (manual scroll, scrubbing) evens them out again.
    */
   private float resolveDistanceAlphaFactor(int sourceIndex) {
      float focus;
      if (this.sourceAlphaTransitionActive && this.sourceAlphaTransitionFrom >= 0 && this.sourceAlphaTransitionTo >= 0) {
         focus = this.sourceAlphaTransitionFrom + (this.sourceAlphaTransitionTo - this.sourceAlphaTransitionFrom) * this.clampAlpha(this.sourceAlphaTransitionProgress);
      } else if (this.visualSourceIndex >= 0) {
         focus = (float)this.visualSourceIndex;
      } else if (this.activeSourceIndex >= 0) {
         focus = (float)this.activeSourceIndex;
      } else {
         // Before the first line: it waits where the sung line sits.
         focus = -1.0F;
      }
      float distance = Math.abs((float)sourceIndex - focus);
      float steps = Math.max(0.0F, distance - 1.0F);
      float factor = Math.max(DISTANCE_ALPHA_FLOOR, (float)Math.pow(DISTANCE_ALPHA_STEP, steps));
      return factor + (1.0F - factor) * this.clampAlpha(this.passedRevealProgress);
   }

   private float resolveCurrentDisplayedMainRowAlpha(int sourceIndex, long renderPositionMs) {
      if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
         if (group.firstMainRowIndex >= 0 && group.firstMainRowIndex < this.rowHolders.size()) {
            RowHolder holder = (RowHolder)this.rowHolders.get(group.firstMainRowIndex);
            return this.clampAlpha(holder.row.getAlpha());
         } else {
            return this.clampAlpha(this.resolveSourceAlpha(sourceIndex, renderPositionMs));
         }
      } else {
         return this.clampAlpha(this.resolveSourceAlpha(sourceIndex, renderPositionMs));
      }
   }

   private float resolveSourceTransitionIncomingStartAlpha(int sourceIndex, long renderPositionMs) {
      return this.isKaraokeSource(sourceIndex) ? 1.0F : this.resolveCurrentDisplayedMainRowAlpha(sourceIndex, renderPositionMs);
   }

   private int resolveTransitionHandoffSourceIndex() {
      if (this.sourceAlphaTransitionActive && this.trackAnimator != null && this.trackAnimator.isRunning() && this.sourceAlphaTransitionTo >= 0 && this.sourceAlphaTransitionTo < this.sourceGroups.size()) {
         return this.sourceAlphaTransitionTo;
      } else {
         return this.resolveSettledSourceIndex();
      }
   }

   private boolean isKaraokeSource(int sourceIndex) {
      if (sourceIndex >= 0 && sourceIndex < this.timedLines.size()) {
         TimedLine line = (TimedLine)this.timedLines.get(sourceIndex);
         if (line.karaokeTimeline != null) {
            return true;
         } else {
            return sourceIndex < this.timedTranslationTimelines.size() && this.timedTranslationTimelines.get(sourceIndex) != null;
         }
      } else {
         return false;
      }
   }

   private void refreshKaraokeGlyphLiftConfiguration() {
      for(int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         boolean karaoke = this.resolveKaraokeTimelineForRow(holder) != null;
         holder.row.setKaraokeGlyphPresentationPx(
               karaoke ? this.karaokeGlyphRestOffsetPx : 0.0F,
               karaoke ? this.karaokeGlyphLongNoteExtraLiftPx : 0.0F,
               karaoke ? this.karaokeGlyphLongNoteBouncePx : 0.0F,
               karaoke ? this.karaokeGlyphLongNoteGlowInnerRadiusPx : 0.0F,
               karaoke ? this.karaokeGlyphLongNoteGlowOuterRadiusPx : 0.0F
         );
      }
   }

   @Nullable
   private KaraokeTimeline resolveKaraokeTimelineForRow(@NonNull RowHolder holder) {
      if (holder.prepCountdown || holder.sourceIndex < 0 || holder.sourceIndex >= this.timedLines.size()) {
         return null;
      }

      if (holder.translation) {
         return holder.sourceIndex < this.timedTranslationTimelines.size() ? (KaraokeTimeline)this.timedTranslationTimelines.get(holder.sourceIndex) : null;
      }

      return ((TimedLine)this.timedLines.get(holder.sourceIndex)).karaokeTimeline;
   }

   private float resolveRowBlurRadiusPx(@NonNull RowHolder holder, boolean allowBlur) {
      return this.resolveRowBlurRadiusPx(holder, allowBlur, this.resolveCollapsedKaraokeSpan(this.resolveRenderPositionMs()));
   }

   private float resolveRowBlurRadiusPx(@NonNull RowHolder holder, boolean allowBlur, @Nullable CollapsedKaraokeSpan collapsedSpan) {
      if (allowBlur && holder.sourceIndex >= 0 && this.isRowNearBlurViewport(holder)) {
         float distance;
         if (collapsedSpan != null) {
            distance = this.resolveBlurSourceDistance(holder.sourceIndex, 0.0F, collapsedSpan);
         } else {
            float focusSourcePosition = this.resolveAnimatedFocusSourcePosition();
            if (focusSourcePosition < 0.0F) {
               return 0.0F;
            }

            distance = this.resolveBlurSourceDistance(holder.sourceIndex, focusSourcePosition, null);
         }

         if (distance <= 0.001F) {
            return 0.0F;
         } else {
            float rawRadiusPx = Math.min(this.rowBlurMaxPx, this.resolveSmoothBlurDistance(distance) * this.rowBlurStepPx);
            return this.quantizeBlurRadiusPx(rawRadiusPx);
         }
      } else {
         return 0.0F;
      }
   }

   private float resolveBlurSourceDistance(int sourceIndex, float focusSourcePosition, @Nullable CollapsedKaraokeSpan collapsedSpan) {
      if (collapsedSpan != null && collapsedSpan.anchorIndex >= 0 && collapsedSpan.targetIndex >= collapsedSpan.anchorIndex) {
         if (sourceIndex >= collapsedSpan.anchorIndex && sourceIndex <= collapsedSpan.targetIndex) {
            return 0.0F;
         }

         if (sourceIndex < collapsedSpan.anchorIndex) {
            return (float)(collapsedSpan.anchorIndex - sourceIndex);
         }

         return (float)(sourceIndex - collapsedSpan.targetIndex);
      }

      return Math.abs((float)sourceIndex - focusSourcePosition);
   }

   private float resolveAnimatedFocusSourcePosition() {
      return this.sourceAlphaTransitionActive && this.sourceAlphaTransitionFrom >= 0 && this.sourceAlphaTransitionTo >= 0 && this.sourceAlphaTransitionFrom != this.sourceAlphaTransitionTo ? (float)this.sourceAlphaTransitionFrom + (float)(this.sourceAlphaTransitionTo - this.sourceAlphaTransitionFrom) * this.sourceAlphaTransitionProgress : (float)this.resolveSettledSourceIndex();
   }

   private float resolveSmoothBlurDistance(float distance) {
      if (distance <= 1.0F) {
         float t = this.clampAlpha(distance);
         return t * t * (3.0F - 2.0F * t);
      } else {
         return distance;
      }
   }

   private boolean isRowNearBlurViewport(@NonNull RowHolder holder) {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      if (innerHeight <= 0) {
         return true;
      } else {
         float trackTranslationY = this.trackContainer.getTranslationY();
         float top = (float)holder.top + trackTranslationY;
         float bottom = (float)holder.bottom + trackTranslationY;
         return bottom >= -this.blurViewportExtraPx && top <= (float)innerHeight + this.blurViewportExtraPx;
      }
   }

   private float quantizeBlurRadiusPx(float radiusPx) {
      if (radiusPx <= 0.01F) {
         return 0.0F;
      } else {
         float quantum = Math.max(0.01F, this.blurRadiusQuantizePx);
         return Math.min(this.rowBlurMaxPx, (float)Math.round(radiusPx / quantum) * quantum);
      }
   }

   private void beginSourceAlphaTransition(int fromSource, int toSource, float outgoingStartAlpha, float incomingStartAlpha) {
      this.sourceAlphaTransitionFrom = fromSource;
      this.sourceAlphaTransitionTo = toSource;
      this.sourceAlphaTransitionProgress = 0.0F;
      this.sourceAlphaTransitionOutgoingStart = this.clampAlpha(outgoingStartAlpha);
      this.sourceAlphaTransitionIncomingStart = this.clampAlpha(incomingStartAlpha);
      this.sourceAlphaTransitionActive = fromSource >= 0 && toSource >= 0 && fromSource != toSource;
   }

   private void updateSourceAlphaTransitionProgress(float progress) {
      if (this.sourceAlphaTransitionActive) {
         this.sourceAlphaTransitionProgress = this.clampAlpha(progress);
      }
   }

   private void clearSourceAlphaTransition() {
      this.sourceAlphaTransitionActive = false;
      this.sourceAlphaTransitionFrom = -1;
      this.sourceAlphaTransitionTo = -1;
      this.sourceAlphaTransitionProgress = 1.0F;
      this.sourceAlphaTransitionOutgoingStart = 1.0F;
      this.sourceAlphaTransitionIncomingStart = 0.6F;
   }

   private float clampAlpha(float alpha) {
      if (alpha < 0.0F) {
         return 0.0F;
      } else {
         return alpha > 1.0F ? 1.0F : alpha;
      }
   }

   private float lerpAlpha(float start, float end, float t) {
      float clamped = this.clampAlpha(t);
      return start + (end - start) * clamped;
   }

   private int withColorAlpha(int color, float alphaRatio) {
      float a = alphaRatio;
      if (alphaRatio < 0.0F) {
         a = 0.0F;
      }

      if (a > 1.0F) {
         a = 1.0F;
      }

      int alpha = Math.round((float)(color >>> 24 & 255) * a);
      return color & 16777215 | alpha << 24;
   }

   private boolean shouldUseHdrHighlightColors() {
      return this.darkMode && this.hdrHighlightEnabled && VERSION.SDK_INT >= 29;
   }

   private long hdrWhiteColorWithAlpha(float alphaRatio) {
      if (!this.shouldUseHdrHighlightColors()) {
         return Color.pack(this.withColorAlpha(this.activeTextColor, alphaRatio));
      } else {
         float alpha = this.clampAlpha(alphaRatio);
         return HdrColor.linearExtendedWhite(this.hdrWhiteRatio, alpha);
      }
   }

   private long hdrSdrWhiteColorWithAlpha(float alphaRatio) {
      if (!this.shouldUseHdrHighlightColors()) {
         return Color.pack(this.withColorAlpha(this.activeTextColor, alphaRatio));
      } else {
         float alpha = this.clampAlpha(alphaRatio);
         return HdrColor.linearExtendedWhite(1.0F, alpha);
      }
   }

   private long hdrHighlightTextColor(float alphaRatio, float hdrProgress, float targetWhiteRatio) {
      int baseColor = this.withColorAlpha(this.activeTextColor, alphaRatio);
      if (!this.shouldUseHdrHighlightColors()) {
         return Color.pack(baseColor);
      }

      return HdrColor.blendTowardLinearExtendedWhite(baseColor, this.clampAlpha(hdrProgress), targetWhiteRatio);
   }

   private int resolveCurrentSourceIndex(long positionMs) {
      if (this.sourceGroups.isEmpty()) {
         return -1;
      } else if (this.timedLines.isEmpty()) {
         return Math.max(0, Math.min(this.resolveSettledSourceIndex(), this.sourceGroups.size() - 1));
      } else {
         int answer = this.resolveTimestampSourceIndex(positionMs);

         if (answer >= 0) {
            int collapsedIndex = this.resolveCollapsedKaraokeScrollIndex(answer, positionMs);
            if (collapsedIndex >= 0) {
               return collapsedIndex;
            }

         }

         return answer;
      }
   }

   private int resolveTimestampSourceIndex(long positionMs) {
      int low = 0;
      int high = this.sourceGroups.size() - 1;
      int answer = -1;

      while(low <= high) {
         int mid = low + high >>> 1;
         long stamp = ((SourceGroup)this.sourceGroups.get(mid)).timeMs;
         if (stamp <= positionMs) {
            answer = mid;
            low = mid + 1;
         } else {
            high = mid - 1;
         }
      }

      return answer;
   }

   private long resolveKaraokeScrollAdvanceMs(int currentSourceIndex, int nextSourceIndex) {
      if (currentSourceIndex >= 0 && nextSourceIndex > currentSourceIndex && nextSourceIndex < this.sourceGroups.size() && this.isKaraokeSource(nextSourceIndex)) {
         long currentStamp = ((SourceGroup)this.sourceGroups.get(currentSourceIndex)).timeMs;
         long nextStamp = ((SourceGroup)this.sourceGroups.get(nextSourceIndex)).timeMs;
         if (currentStamp >= 0L && nextStamp > currentStamp) {
            long gapMs = nextStamp - currentStamp;
            long curveSyncedAdvanceMs = Math.min(
                  this.karaokeScrollCurveAdvanceMs,
                  Math.max(0L, gapMs / 2L)
            );
            long currentMotionEndMs = this.resolveKaraokeSourceMotionEndMs(currentSourceIndex);
            return KaraokeScrollTimingPolicy.resolveAdvanceMs(
                  currentStamp,
                  nextStamp,
                  currentMotionEndMs,
                  curveSyncedAdvanceMs,
                  TRACK_SCROLL_ANIM_MS
            );
         } else {
            return 0L;
         }
      } else {
         return 0L;
      }
   }

   private long resolveKaraokeSourceMotionEndMs(int sourceIndex) {
      if (!this.isKaraokeSource(sourceIndex)) {
         return Long.MIN_VALUE;
      }

      TimedLine line = sourceIndex < this.timedLines.size()
            ? (TimedLine)this.timedLines.get(sourceIndex)
            : null;
      KaraokeTimeline mainTimeline = line == null ? null : line.karaokeTimeline;
      KaraokeTimeline translationTimeline = sourceIndex < this.timedTranslationTimelines.size()
            ? (KaraokeTimeline)this.timedTranslationTimelines.get(sourceIndex)
            : null;
      return Math.max(
            this.resolveKaraokeTimelineMotionEndMs(mainTimeline),
            this.resolveKaraokeTimelineMotionEndMs(translationTimeline)
      );
   }

   private int resolveCollapsedKaraokeScrollIndex(int timestampSourceIndex, long positionMs) {
      CollapsedKaraokeSpan span = this.resolveCollapsedKaraokeSpan(timestampSourceIndex, positionMs);
      return span == null ? -1 : (positionMs >= span.targetTimeMs ? span.targetIndex : span.anchorIndex);
   }

   @Nullable
   private CollapsedKaraokeSpan resolveCollapsedKaraokeSpan(long positionMs) {
      int timestampSourceIndex = this.resolveTimestampSourceIndex(positionMs);
      return timestampSourceIndex < 0 ? null : this.resolveCollapsedKaraokeSpan(timestampSourceIndex, positionMs);
   }

   @Nullable
   private CollapsedKaraokeSpan resolveCollapsedKaraokeSpan(int timestampSourceIndex, long positionMs) {
      // Monet must show every lyric line: folding two fast lines into a scroll transition
      // silently skipped their colour sweep. Keep the active index strictly timestamp-driven.
      return null;
   }

   @Nullable
   private CollapsedKaraokeSpan resolveCollapsedKaraokeSpanFromAnchor(int anchorIndex, int timestampSourceIndex, long positionMs) {
      if (anchorIndex < 0) {
         return null;
      }

      for(int skippedCount = KARAOKE_SCROLL_COLLAPSE_MAX_SKIPPED_SOURCES; skippedCount >= 1; --skippedCount) {
         if (this.isCollapsedKaraokeSpan(anchorIndex, skippedCount)) {
            int targetIndex = anchorIndex + skippedCount + 1;
            int lastSkippedIndex = anchorIndex + skippedCount;
            SourceGroup targetGroup = (SourceGroup)this.sourceGroups.get(targetIndex);
            long lastSkippedTimeMs = ((SourceGroup)this.sourceGroups.get(lastSkippedIndex)).timeMs;
            long foldedMotionEndMs = this.resolveKaraokeSpanMotionEndMs(anchorIndex, lastSkippedIndex);
            long gapMs = targetGroup.timeMs - lastSkippedTimeMs;
            long curveSyncedAdvanceMs = Math.min(
                  this.karaokeScrollCurveAdvanceMs,
                  Math.max(0L, gapMs / 2L)
            );
            long advanceMs = KaraokeScrollTimingPolicy.resolveAdvanceMs(
                  lastSkippedTimeMs,
                  targetGroup.timeMs,
                  foldedMotionEndMs,
                  curveSyncedAdvanceMs,
                  TRACK_SCROLL_ANIM_MS
            );
            long scrollStartMs = Math.max(targetGroup.timeMs - advanceMs, lastSkippedTimeMs);
            if (foldedMotionEndMs != Long.MIN_VALUE && foldedMotionEndMs > targetGroup.timeMs) {
               // Any folded row can still own visible glyph motion here, not just the last row.
               // Keep A/B/C alive until the longest real tail ends instead of clipping B because
               // a later, shorter row happened to be the chronological neighbour of the target.
               long settledTailMs = foldedMotionEndMs > Long.MAX_VALUE - KaraokeScrollTimingPolicy.MIN_POST_HIGHLIGHT_HOLD_MS
                     ? Long.MAX_VALUE
                     : foldedMotionEndMs + KaraokeScrollTimingPolicy.MIN_POST_HIGHLIGHT_HOLD_MS;
               scrollStartMs = Math.max(scrollStartMs, settledTailMs);
            }
            long endTimeMs = Math.max(targetGroup.timeMs, scrollStartMs);
            boolean timestampInsideFoldedRows = timestampSourceIndex >= anchorIndex
                  && timestampSourceIndex <= lastSkippedIndex;
            boolean waitingForOverlappingTail = timestampSourceIndex == targetIndex
                  && positionMs < scrollStartMs
                  && scrollStartMs > targetGroup.timeMs;
            if (timestampInsideFoldedRows || waitingForOverlappingTail) {
               return new CollapsedKaraokeSpan(
                     anchorIndex,
                     lastSkippedIndex,
                     targetIndex,
                     scrollStartMs,
                     targetGroup.timeMs,
                     endTimeMs
               );
            }
         }
      }

      return null;
   }

   private long resolveKaraokeSpanMotionEndMs(int firstSourceIndex, int lastSourceIndex) {
      long motionEndMs = Long.MIN_VALUE;
      int safeFirst = Math.max(0, firstSourceIndex);
      int safeLast = Math.min(lastSourceIndex, this.sourceGroups.size() - 1);
      for(int sourceIndex = safeFirst; sourceIndex <= safeLast; ++sourceIndex) {
         motionEndMs = Math.max(motionEndMs, this.resolveKaraokeSourceMotionEndMs(sourceIndex));
      }
      return motionEndMs;
   }

   private boolean isCollapsedKaraokeSpan(int anchorIndex, int skippedCount) {
      int targetIndex = anchorIndex + skippedCount + 1;
      if (anchorIndex < 0 || skippedCount <= 0 || skippedCount > KARAOKE_SCROLL_COLLAPSE_MAX_SKIPPED_SOURCES || targetIndex >= this.sourceGroups.size()) {
         return false;
      }

      for(int i = anchorIndex; i <= targetIndex; ++i) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(i);
         if (group.prepCountdown || group.timeMs < 0L || !this.isKaraokeSource(i)) {
            return false;
         }
      }

      for(int i = anchorIndex + 1; i <= anchorIndex + skippedCount; ++i) {
         if (!this.isCollapsedKaraokeSkippedSourceTooFast(i)) {
            return false;
         }
      }

      long skippedStamp = ((SourceGroup)this.sourceGroups.get(anchorIndex + skippedCount)).timeMs;
      long targetStamp = ((SourceGroup)this.sourceGroups.get(targetIndex)).timeMs;
      return targetStamp > skippedStamp && this.canFitCollapsedKaraokeSpan(anchorIndex, anchorIndex + skippedCount);
   }

   private boolean isCollapsedKaraokeSkippedSourceTooFast(int sourceIndex) {
      if (sourceIndex <= 0 || sourceIndex + 1 >= this.sourceGroups.size()) {
         return false;
      }

      long previousStamp = ((SourceGroup)this.sourceGroups.get(sourceIndex - 1)).timeMs;
      long stamp = ((SourceGroup)this.sourceGroups.get(sourceIndex)).timeMs;
      long nextStamp = ((SourceGroup)this.sourceGroups.get(sourceIndex + 1)).timeMs;
      if (previousStamp < 0L || stamp <= previousStamp || nextStamp <= stamp) {
         return false;
      }

      return KaraokeScrollTimingPolicy.shouldCollapseIntermediateLine(
            previousStamp,
            stamp,
            nextStamp,
            KARAOKE_SCROLL_COLLAPSE_GAP_MAX_MS
      );
   }

   private boolean canFitCollapsedKaraokeSpan(int firstSourceIndex, int lastSourceIndex) {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      if (innerHeight <= 0 || firstSourceIndex < 0 || lastSourceIndex < firstSourceIndex || lastSourceIndex >= this.sourceGroups.size()) {
         return false;
      }

      SourceGroup firstGroup = (SourceGroup)this.sourceGroups.get(firstSourceIndex);
      SourceGroup lastGroup = (SourceGroup)this.sourceGroups.get(lastSourceIndex);
      if (firstGroup.firstRowIndex < 0 || lastGroup.lastRowIndex < 0 || lastGroup.lastRowIndex >= this.rowHolders.size()) {
         return false;
      }

      RowHolder lastRow = (RowHolder)this.rowHolders.get(lastGroup.lastRowIndex);
      float visibleTop = firstGroup.topYInTrack;
      float visibleBottom = (float)lastRow.bottom;
      float requiredHeight = Math.max(0.0F, visibleBottom - visibleTop);
      float anchorY = this.resolveSourceAnchorY(innerHeight, firstSourceIndex);
      float availableBelowAnchor = (float)innerHeight - anchorY - (float)this.rowHeightPx * 0.35F;
      return requiredHeight <= Math.max((float)this.rowHeightPx, availableBelowAnchor);
   }

   private void startTrackAnimatorTo(float startY, float targetY, @Nullable LagSession lagSession, int targetSourceIndex) {
      this.startTrackAnimatorTo(startY, targetY, lagSession, targetSourceIndex, this.resolveSettledSourceIndex());
   }

   private void startTrackAnimatorTo(float startY, float targetY, @Nullable final LagSession lagSession, final int targetSourceIndex, int fromSourceIndex) {
      // The line it scrolls to leads the chain; the rows behind are pulled along as it moves.
      if (this.lagChain != null) this.lagChain.setHead(targetSourceIndex, false);
      this.kickLagChain();
      float animationStartY = startY;
      boolean relayFromRunningAnimation = this.trackAnimator != null && this.trackAnimator.isRunning();
      float relayVelocityPxPerMs = relayFromRunningAnimation ? this.trackScrollVelocityPxPerMs : 0.0F;
      if (this.trackAnimator != null) {
         this.stopTrackAnimatorForVisualHandoff();
         animationStartY = this.trackContainer.getTranslationY();
      }

      if (Math.abs(animationStartY - targetY) < 0.5F) {
         this.trackContainer.setTranslationY(targetY);
         this.updateSourceAlphaTransitionProgress(1.0F);
         this.commitVisualSourceIndex(targetSourceIndex);
         long renderPositionMs = this.resolveRenderPositionMs();
         this.refreshRowAlphaState(renderPositionMs);
         this.refreshPrepCountdownRows(renderPositionMs);
         this.clearSourceAlphaTransition();
         this.resetTrackScrollMotionSample();
         this.kickLagChain();
      } else {
         this.activeLagSession = lagSession;
         float fromSourceTopAtStart = this.resolveSourceTopYInTrack(fromSourceIndex);
         float targetSourceTopAtStart = this.resolveSourceTopYInTrack(targetSourceIndex);
         final float handoffStartY = animationStartY;
         // A highlight handover begun while browsing carries on from where it is.
         final float alphaStartProgress = this.sourceAlphaTransitionActive ? this.clampAlpha(this.sourceAlphaTransitionProgress) : 0.0F;
         final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(new float[]{handoffStartY, targetY});
         this.trackAnimator = animator;
         animator.setDuration(TRACK_SCROLL_ANIM_MS);
         float relayStartSlope = relayFromRunningAnimation
               ? TrackScrollRelayPolicy.resolveNormalizedStartSlope(
                     relayVelocityPxPerMs,
                     handoffStartY,
                     targetY,
                     TRACK_SCROLL_ANIM_MS
               )
               : 0.0F;
         if (relayStartSlope > 0.001F) {
            animator.setInterpolator(input ->
                  TrackScrollRelayPolicy.interpolate(input, relayStartSlope));
         } else {
            animator.setInterpolator(this.trackScrollInterpolator);
         }
         this.trackScrollLastSampleY = handoffStartY;
         this.trackScrollLastSampleUptimeMs = android.os.SystemClock.uptimeMillis();
         animator.addUpdateListener((a) -> {
            float baseTrackY = (Float)a.getAnimatedValue();
            float progress = a.getAnimatedFraction();
            float currentTrackY = this.resolveTrackTranslationYWithGeometryCompensation(baseTrackY, fromSourceIndex, fromSourceTopAtStart, targetSourceIndex, targetSourceTopAtStart, progress);
            // 句间过渡这 920ms 里，补偿后的轨道位置是小数。逐帧用小数 translationY 画文字，
            // 每个字形的次像素定位都要重算一遍笔画灰度，60Hz 低端机上看起来就是整块歌词在颤，
            // 正好是“这一句唱完、下一句接上”的那一下。落笔一律对齐整像素，缓动仍按浮点算。
            currentTrackY = Math.round(currentTrackY);
            this.trackContainer.setTranslationY(currentTrackY);
            this.updateTrackScrollMotionSample(currentTrackY);
            this.updateSourceAlphaTransitionProgress(alphaStartProgress + (1.0F - alphaStartProgress) * progress);
            long renderPositionMs = this.resolveRenderPositionMs();
            this.refreshRowAlphaState(renderPositionMs);
            this.refreshPrepCountdownRows(renderPositionMs);

         });
         animator.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator animation) {
               boolean visualHandoffCancel = NowPlayingLyricsTickerView.this.visualHandoffCancelledTrackAnimator == animator;
               if (visualHandoffCancel) {
                  if (NowPlayingLyricsTickerView.this.trackAnimator == animator) {
                     NowPlayingLyricsTickerView.this.trackAnimator = null;
                  }

                  if (NowPlayingLyricsTickerView.this.visualHandoffCancelledTrackAnimator == animator) {
                     NowPlayingLyricsTickerView.this.visualHandoffCancelledTrackAnimator = null;
                  }

                  if (NowPlayingLyricsTickerView.this.activeLagSession != null && NowPlayingLyricsTickerView.this.activeLagSession == lagSession) {
                     NowPlayingLyricsTickerView.this.activeLagSession = null;
                  }

                  return;
               }

               boolean completed = NowPlayingLyricsTickerView.this.trackAnimator == animator;
               if (completed) {
                  NowPlayingLyricsTickerView.this.trackAnimator = null;
                  NowPlayingLyricsTickerView.this.resetTrackScrollMotionSample();
               }

               NowPlayingLyricsTickerView.this.updateSourceAlphaTransitionProgress(1.0F);
               if (completed) {
                  NowPlayingLyricsTickerView.this.commitVisualSourceIndex(targetSourceIndex);
                  NowPlayingLyricsTickerView.this.trackContainer.setTranslationY(NowPlayingLyricsTickerView.this.resolveTrackTranslationY(targetSourceIndex));
               }

               NowPlayingLyricsTickerView.this.clearSourceAlphaTransition();
               long renderPositionMs = NowPlayingLyricsTickerView.this.resolveRenderPositionMs();
               NowPlayingLyricsTickerView.this.refreshRowAlphaState(renderPositionMs);
               NowPlayingLyricsTickerView.this.refreshPrepCountdownRows(renderPositionMs);
               // The rows carry on settling by themselves.
               NowPlayingLyricsTickerView.this.kickLagChain();

            }

            public void onAnimationCancel(Animator animation) {
               boolean visualHandoffCancel = NowPlayingLyricsTickerView.this.visualHandoffCancelledTrackAnimator == animator;
               if (NowPlayingLyricsTickerView.this.trackAnimator == animator) {
                  NowPlayingLyricsTickerView.this.trackAnimator = null;
               }

               if (!visualHandoffCancel) {
                  NowPlayingLyricsTickerView.this.resetTrackScrollMotionSample();
                  NowPlayingLyricsTickerView.this.clearSourceAlphaTransition();
                  long renderPositionMs = NowPlayingLyricsTickerView.this.resolveRenderPositionMs();
                  NowPlayingLyricsTickerView.this.refreshRowAlphaState(renderPositionMs);
                  NowPlayingLyricsTickerView.this.refreshPrepCountdownRows(renderPositionMs);
               }

               if (NowPlayingLyricsTickerView.this.activeLagSession != null && NowPlayingLyricsTickerView.this.activeLagSession == lagSession) {
                  NowPlayingLyricsTickerView.this.activeLagSession = null;
               }

            }
         });
         animator.start();
      }
   }

   private void cancelPreScrollAnimator() {
      ValueAnimator animator = this.preScrollAnimator;
      this.preScrollAnimator = null;
      this.preScrollTarget = -1;
      if (animator != null) {
         try {
            animator.cancel();
         } catch (Throwable ignored) {
         }
      }
   }

   /**
    * Moves the rail toward the next line during the usual pre-scroll lead, without changing the
    * active/visual source. The highlight and colour therefore stay on the current line until the
    * next timestamp, while the next row still arrives in place seamlessly on the beat.
    */
   private void maybeStartPreScroll(long renderPositionMs) {
      if (this.usesFixedCenterRainbowRail())
         return;
      if (this.preScrollAnimator != null || this.manualScrollActive || this.progressScrubbingActive
            || this.sourceAlphaTransitionActive || this.trackAnimator != null && this.trackAnimator.isRunning()
            || !this.tickerEnabled || !this.playbackRunning || this.timedLines.isEmpty()
            || this.getWidth() <= 0 || this.getHeight() <= 0) {
         return;
      }
      int current = this.activeSourceIndex;
      if (current < 0 || current != this.visualSourceIndex) {
         return;
      }
      int next = current + 1;
      if (next >= this.sourceGroups.size() || next >= this.timedLines.size()) {
         return;
      }
      SourceGroup currentGroup = (SourceGroup)this.sourceGroups.get(current);
      SourceGroup nextGroup = (SourceGroup)this.sourceGroups.get(next);
      if (currentGroup.prepCountdown || nextGroup.prepCountdown) {
         return;
      }
      long nextStamp = nextGroup.timeMs;
      long currentStamp = currentGroup.timeMs;
      if (currentStamp < 0L || nextStamp <= currentStamp) {
         return;
      }
      long advanceMs = this.resolveKaraokeScrollAdvanceMs(current, next);
      if (advanceMs <= 0L) {
         return;
      }
      long startMs = nextStamp - advanceMs;
      if (renderPositionMs < startMs || renderPositionMs >= nextStamp) {
         return;
      }
      float startY = this.trackContainer.getTranslationY();
      float targetY = this.resolveTrackTranslationY(next);
      if (Math.abs(startY - targetY) < 0.5F) {
         return;
      }
      long durationMs = Math.max(1L, nextStamp - renderPositionMs);
      final ValueAnimator animator = com.lab.hv.RustValueAnimator.ofFloat(new float[]{startY, targetY});
      this.preScrollAnimator = animator;
      this.preScrollTarget = next;
      animator.setDuration(durationMs);
      animator.setInterpolator(this.trackScrollInterpolator);
      if (this.lagChain != null) {
         this.lagChain.setHead(next, false);
      }
      this.kickLagChain();
      animator.addUpdateListener((a) -> {
         if (this.preScrollAnimator != animator) return;
         float currentY = (Float)a.getAnimatedValue();
         this.trackContainer.setTranslationY(currentY);
         this.updateTrackScrollMotionSample(currentY);
      });
      animator.addListener(new AnimatorListenerAdapter() {
         public void onAnimationEnd(Animator animation) {
            if (NowPlayingLyricsTickerView.this.preScrollAnimator != animation) return;
            NowPlayingLyricsTickerView.this.preScrollAnimator = null;
            NowPlayingLyricsTickerView.this.preScrollTarget = -1;
            NowPlayingLyricsTickerView.this.trackContainer.setTranslationY(targetY);
            NowPlayingLyricsTickerView.this.resetTrackScrollMotionSample();
            NowPlayingLyricsTickerView.this.refreshRowAlphaState(NowPlayingLyricsTickerView.this.resolveRenderPositionMs());
            NowPlayingLyricsTickerView.this.kickLagChain();
         }
      });
      animator.start();
   }

   private void stopTrackAnimator() {
      this.stopTrackAnimator(false);
   }

   private void stopTrackAnimatorForVisualHandoff() {
      this.stopTrackAnimator(true);
   }

   private void stopTrackAnimator(boolean preserveVisualState) {
      this.cancelPreScrollAnimator();
      if (this.trackAnimator != null) {
         ValueAnimator animator = this.trackAnimator;
         if (preserveVisualState) {
            this.visualHandoffCancelledTrackAnimator = animator;
         }

         try {
            animator.cancel();
         } catch (Throwable var2) {
            if (this.visualHandoffCancelledTrackAnimator == animator) {
               this.visualHandoffCancelledTrackAnimator = null;
            }
         }

         if (this.trackAnimator == animator) {
            this.trackAnimator = null;
         }

         if (this.visualHandoffCancelledTrackAnimator == animator) {
            this.visualHandoffCancelledTrackAnimator = null;
         }
      }
      if (!preserveVisualState) {
         this.resetTrackScrollMotionSample();
      }
   }

   private void updateTrackScrollMotionSample(float currentY) {
      long nowMs = android.os.SystemClock.uptimeMillis();
      if (!Float.isNaN(this.trackScrollLastSampleY)
            && this.trackScrollLastSampleUptimeMs != Long.MIN_VALUE) {
         long elapsedMs = nowMs - this.trackScrollLastSampleUptimeMs;
         if (elapsedMs > 0L && elapsedMs <= 100L) {
            float instantaneousVelocity = (currentY - this.trackScrollLastSampleY) / (float)elapsedMs;
            this.trackScrollVelocityPxPerMs = this.trackScrollVelocityPxPerMs * 0.25F
                  + instantaneousVelocity * 0.75F;
         }
      }
      this.trackScrollLastSampleY = currentY;
      this.trackScrollLastSampleUptimeMs = nowMs;
   }

   private void resetTrackScrollMotionSample() {
      this.trackScrollVelocityPxPerMs = 0.0F;
      this.trackScrollLastSampleY = Float.NaN;
      this.trackScrollLastSampleUptimeMs = Long.MIN_VALUE;
   }

   private void commitVisualSourceIndex(int sourceIndex) {
      int clampedSourceIndex = sourceIndex;
      if (sourceIndex < 0 || sourceIndex >= this.sourceGroups.size()) {
         clampedSourceIndex = -1;
      }

      if (this.visualSourceIndex != clampedSourceIndex) {
         this.visualSourceIndex = clampedSourceIndex;
         this.refreshRowColors();
      }
   }

   private int resolveSettledSourceIndex() {
      if (this.visualSourceIndex >= 0 && this.visualSourceIndex < this.sourceGroups.size()) {
         return this.visualSourceIndex;
      } else {
         return this.activeSourceIndex >= 0 && this.activeSourceIndex < this.sourceGroups.size() ? this.activeSourceIndex : -1;
      }
   }

   private void prewarmRowBlurMasks() {
      if (!(this.blurRadiusQuantizePx <= 0.01F) && !(this.rowBlurMaxPx <= 0.01F)) {
         int steps = Math.max(1, (int)Math.ceil((double)(this.rowBlurMaxPx / this.blurRadiusQuantizePx)));

         for(int i = 1; i <= steps; ++i) {
            SPText.prewarmBlurMaskRadiusPx(Math.min(this.rowBlurMaxPx, this.blurRadiusQuantizePx * (float)i));
         }

      }
   }

   // ---- the rows' lag: a chain of springs (LyricLagChain, rust/lyricchain) ----

   /** Every row back at its place at once, the chain still. */
   private void clearRowLagAnimations() {
      ++this.rowLagAnimToken;
      this.activeLagSession = null;
      if (this.lagChain == null || this.trackContainer == null) return;
      this.stopLagChain();
      this.lagChain.reset(this.trackContainer.getTranslationY());
      for (int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         if (holder.row.getTranslationY() != 0.0F) {
            holder.row.setTranslationY(0.0F);
            this.refreshRowEdgeFadeState(holder);
         }
      }
   }

   /** The rows settle back by themselves (the chain carries on from where it is). */
   private void releaseTrackedLagRowsToRest() {
      this.kickLagChain();
   }

   /**
    * A line change: the new line takes the lead and the chain is woken; the pull itself comes from
    * the track moving. No session object any more (kept in the signature for the callers).
    */
   @Nullable
   private LagSession buildDirectionalLagSession(int fromSourceIndex, int toSourceIndex, float trackStartY, float trackTargetY) {
      if (this.lagChain != null) this.lagChain.setHead(toSourceIndex, false);
      this.kickLagChain();
      return null;
   }

   /** Starts stepping the chain once per frame, just before drawing (so it sees the track's final place). */
   private void kickLagChain() {
      if (this.lagChain == null || !this.lagChain.isNative() || this.rowHolders.isEmpty()) return;
      this.syncLagChainRows();
      if (!this.lagChainRunning) {
         this.lagChainRunning = true;
         this.lagChainLastStepNs = 0L;
         this.getViewTreeObserver().addOnPreDrawListener(this.lagChainPreDraw);
      }
      this.invalidate();
   }

   private void stopLagChain() {
      if (this.lagChainRunning) {
         this.lagChainRunning = false;
         this.getViewTreeObserver().removeOnPreDrawListener(this.lagChainPreDraw);
      }
   }

   /** The rows' places and lines, as laid out now. */
   private void syncLagChainRows() {
      int count = this.rowHolders.size();
      // 行数变少时，原来只在“变多”才重建，于是短数组比 count 长的状态会一直存在，
      // 下面那两句 copyOf 就变成每帧各分配一个数组（60Hz 下每秒 120 个），低端机直接
      // 在 GC 上抖帧。这里改成只要长度不等就重建到精确大小，稳态零分配。
      if (this.lagChainTops.length != count) {
         this.lagChainTops = new float[count];
         this.lagChainSources = new int[count];
      }
      for (int i = 0; i < count; ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         this.lagChainTops[i] = (float)holder.top;
         this.lagChainSources[i] = holder.sourceIndex;
      }
      this.lagChain.setRows(this.lagChainTops, this.lagChainSources, count, (float)this.rowHeightPx);
   }

   /** One step of the chain, with the track where it will be drawn this frame. */
   private boolean stepLagChain() {
      if (!this.lagChainRunning) return true;
      if (this.manualScrollActive || this.progressScrubbingActive || this.rowHolders.isEmpty()) {
         // The user moves the lyrics: rows follow exactly.
         this.clearRowLagAnimations();
         return true;
      }
      long now = System.nanoTime();
      float dt = this.lagChainLastStepNs == 0L ? 1.0F / 120.0F : Math.min(0.05F, (float)(now - this.lagChainLastStepNs) / 1.0E9F);
      this.lagChainLastStepNs = now;
      this.syncLagChainRows();
      boolean resting = this.lagChain.step(dt, this.trackContainer.getTranslationY());
      for (int i = 0; i < this.rowHolders.size(); ++i) {
         RowHolder holder = (RowHolder)this.rowHolders.get(i);
         // 行滞后位移同样要落在整像素上：小数 offset 会让这一行文字每帧重新做一次次像素
         // 定位，配合轨道的整像素对齐才是"文字不颤"。0.05px 的差异肉眼无感。
         float offset = Math.round(this.lagChain.offset(i));
         if (Math.abs(holder.row.getTranslationY() - offset) > 0.05F || (offset == 0.0F && holder.row.getTranslationY() != 0.0F)) {
            holder.row.setTranslationY(offset);
            this.refreshRowEdgeFadeState(holder);
         }
      }
      if (resting && (this.trackAnimator == null || !this.trackAnimator.isRunning())) {
         this.stopLagChain();
      } else {
         this.postInvalidateOnAnimation();
      }
      return true;
   }

   private float resolveTrackTranslationYWithGeometryCompensation(float baseTrackY, int fromSourceIndex, float fromSourceTopAtStart, int targetSourceIndex, float targetSourceTopAtStart, float progress) {
      float t = this.clampAlpha(progress);
      float fromShift = this.resolveSourceTopShiftY(fromSourceIndex, fromSourceTopAtStart);
      float targetShift = this.resolveSourceTopShiftY(targetSourceIndex, targetSourceTopAtStart);
      float compensationY = 0.0F;
      boolean hasFromShift = !Float.isNaN(fromShift);
      boolean hasTargetShift = !Float.isNaN(targetShift);
      if (hasFromShift && hasTargetShift) {
         compensationY = fromShift + (targetShift - fromShift) * t;
      } else if (hasTargetShift) {
         compensationY = targetShift * t;
      } else if (hasFromShift) {
         compensationY = fromShift * (1.0F - t);
      }

      return this.clampTrackTranslationY(baseTrackY + compensationY);
   }

   private float resolveSourceTopShiftY(int sourceIndex, float sourceTopAtStart) {
      return !Float.isNaN(sourceTopAtStart) && sourceIndex >= 0 && sourceIndex < this.sourceGroups.size() ? sourceTopAtStart - ((SourceGroup)this.sourceGroups.get(sourceIndex)).topYInTrack : Float.NaN;
   }

   private float resolveSourceTopYInTrack(int sourceIndex) {
      return sourceIndex >= 0 && sourceIndex < this.sourceGroups.size() ? ((SourceGroup)this.sourceGroups.get(sourceIndex)).topYInTrack : Float.NaN;
   }

   /**
    * 文字轨道位移一律对齐到整像素。逐帧用小数 translationY 画文字时，字形的次像素定位每帧
    * 都会微调一次笔画灰度，LCD 屏上看起来就是整块歌词在"颤"——vivo Y35+ 这类 720p 机最明显。
    * 舍入只发生在落笔这一刻，缓动曲线本身仍按浮点算。
    */
   private float resolveTrackTranslationY(int sourceIndex) {
      return Math.round(this.resolveTrackTranslationYExact(sourceIndex));
   }

   private float resolveTrackTranslationYExact(int sourceIndex) {
      if (sourceIndex < 0 && !this.timedLines.isEmpty() && !this.sourceGroups.isEmpty()) {
         // Before the first line is sung it already waits where the sung line sits. Resting the
         // track at the top instead left the first line far below (past the top spacer), so the
         // first line change was one long scroll with no pull, as no line was there to lag from.
         sourceIndex = 0;
      }
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      if (innerHeight <= 0) {
         return 0.0F;
      } else {
         float contentHeight = (float)Math.max(1, this.contentHeightPx);
         if (!this.sourceGroups.isEmpty() && sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
            float anchorY = this.resolveSourceAnchorY(innerHeight, sourceIndex);
            float target = anchorY - ((SourceGroup)this.sourceGroups.get(sourceIndex)).topYInTrack;
            if (contentHeight <= (float)innerHeight) {
               return ((float)innerHeight - contentHeight) * 0.5F;
            } else {
               float minY = this.resolveScrollableMinY(innerHeight, contentHeight);
               if (target < minY) {
                  target = minY;
               }

               float maxY = this.resolveScrollableMaxY(innerHeight);
               if (target > maxY) {
                  target = maxY;
               }

               return target;
            }
         } else {
            return contentHeight <= (float)innerHeight ? ((float)innerHeight - contentHeight) * 0.5F : 0.0F;
         }
      }
   }

   private float resolveActiveAnchorY(int innerHeight) {
      // Wide: four rows down, but never past the upper third of a short column (a phone turned
      // sideways), or the line being sung sits near the bottom with one line left below it.
      float anchor = this.wideAnchorMode
            ? Math.min((float)this.rowHeightPx * 4.0F, (float)innerHeight * this.wideAnchorShare)
            : (float)this.rowHeightPx * 1.35F;
      float min = (float)this.rowHeightPx * 0.5F;
      float max = Math.max(min, (float)innerHeight - (float)this.rowHeightPx * 0.5F);
      if (anchor < min) {
         anchor = min;
      }

      if (anchor > max) {
         anchor = max;
      }

      return anchor;
   }

   /**
    * Where a line's top rests while it is sung: near the top as {@link #resolveActiveAnchorY}, or,
    * centred, so that the whole line (wrapped rows and translation too) sits in the middle.
    */
   private float resolveSourceAnchorY(int innerHeight, int sourceIndex) {
      if (!this.usesCenterAnchorRail()) {
         return this.resolveActiveAnchorY(innerHeight);
      }
      float groupHeight = (float)this.rowHeightPx;
      if (sourceIndex >= 0 && sourceIndex < this.sourceGroups.size()) {
         SourceGroup group = (SourceGroup)this.sourceGroups.get(sourceIndex);
         if (group.lastRowIndex >= 0 && group.lastRowIndex < this.rowHolders.size()) {
            groupHeight = Math.max(1.0F, (float)((RowHolder)this.rowHolders.get(group.lastRowIndex)).bottom - group.topYInTrack);
         }
      }
      float min = (float)this.rowHeightPx * 0.5F;
      return Math.max(min, ((float)innerHeight - groupHeight) * 0.5F);
   }

   /**
    * How far down the lines may go: the content's head at the top, or, centred, far enough for
    * the first line to reach the middle (the space above it is shorter than half the view).
    */
   private float resolveScrollableMaxY(int innerHeight) {
      if (!this.usesCenterAnchorRail() || this.sourceGroups.isEmpty()) {
         return 0.0F;
      }
      SourceGroup first = (SourceGroup)this.sourceGroups.get(0);
      return Math.max(0.0F, this.resolveSourceAnchorY(innerHeight, 0) - first.topYInTrack);
   }

   /**
    * How far up the lines may go: past the content's foot, far enough for the last line to reach
    * the line-being-sung position. Before, the content stopped at the bottom of the view, so the
    * last lines never came up to it (they stayed low, in the edge fade) and could not be
    * scrolled to.
    */
   private float resolveScrollableMinY(int innerHeight, float contentHeight) {
      float minY = (float)innerHeight - contentHeight;
      if (!this.sourceGroups.isEmpty()) {
         SourceGroup last = (SourceGroup)this.sourceGroups.get(this.sourceGroups.size() - 1);
         minY = Math.min(minY, this.resolveSourceAnchorY(innerHeight, this.sourceGroups.size() - 1) - last.topYInTrack);
      }

      return minY;
   }

   private float clampTrackTranslationY(float value) {
      int innerHeight = this.getHeight() - this.getPaddingTop() - this.getPaddingBottom();
      float contentHeight = (float)Math.max(1, this.contentHeightPx);
      if (innerHeight <= 0) {
         return 0.0F;
      } else if (contentHeight <= (float)innerHeight) {
         return Math.round(((float)innerHeight - contentHeight) * 0.5F);
      } else {
         float minY = this.resolveScrollableMinY(innerHeight, contentHeight);
         float maxY = this.resolveScrollableMaxY(innerHeight);
         if (value < minY) {
            return Math.round(minY);
         } else {
            return Math.round(value > maxY ? maxY : value);
         }
      }
   }

   private long resolveRenderPositionMs() {
      // 只有真正在歌词帧回调里（timedLyricsFrameDispatching）才用本帧统一的帧时间戳；
      // 其余时刻一律按现在取。上一版这里只看 frameRenderPositionMs 有没有被写过，于是
      // postDelayed 空闲唤醒、seek、布局这些非帧路径会读到上一次帧留下的旧毫秒——位置
      // 永远停在那一毫秒，判定不出“已经唱到下一句”，整页歌词就此不再跳转。
      return this.timedLyricsFrameDispatching && this.frameRenderPositionMs != Long.MIN_VALUE
            ? this.frameRenderPositionMs
            : this.resolveRenderPositionMsLive();
   }

   private long resolveRenderPositionMsLive() {
      return this.resolveRenderPositionMs(SystemClock.uptimeMillis());
   }

   private long resolveRenderPositionMs(long nowMs) {
      if (!this.tickerEnabled && !this.compactPlaybackClockEnabled) {
         this.lastVisualPositionMs = this.reportedPlaybackPositionMs;
         return this.reportedPlaybackPositionMs;
      } else if (!this.playbackRunning) {
         this.lastVisualPositionMs = this.reportedPlaybackPositionMs;
         return this.reportedPlaybackPositionMs;
      } else {
         long dt = Math.max(0L, nowMs - this.reportedUptimeMs);
         long value = this.reportedPlaybackPositionMs + Math.round((float)dt * this.reportedPlaybackSpeed);
         // 播放中视觉时间只许前进。位置每 250ms 才校正一次，校正方向可能往回十几毫秒；只要
         // 采样点倒退，"position >= 边界"这类判断（换行提前量、折叠跳行、逐字高亮）就会在
         // 边界上反复翻转，整块歌词被反反复复地重排+重启动画，看上去就是抖。真正的 seek
         // 由 positionDiscontinuity() 把这里的记忆清掉。
         if (this.lastVisualPositionMs != Long.MIN_VALUE && value < this.lastVisualPositionMs) {
            value = this.lastVisualPositionMs;
         }
         this.lastVisualPositionMs = value;
         return value;
      }
   }

   private static float sanitizePlaybackSpeed(float playbackSpeed) {
      if (Float.isNaN(playbackSpeed) || Float.isInfinite(playbackSpeed) || playbackSpeed <= 0.0F) {
         return 1.0F;
      }

      return Math.max(0.1F, Math.min(4.0F, playbackSpeed));
   }

   @NonNull
   private RowSourceMatch resolveRowSourceMatch(@NonNull String sourceText, @NonNull String rowText, int searchStartUtf16, int fallbackStartCodePoint) {
      int rowCodePointCount = rowText.codePointCount(0, rowText.length());
      int sourceCodePointCount = sourceText.codePointCount(0, sourceText.length());
      int safeFallbackStart = Math.max(0, Math.min(sourceCodePointCount, fallbackStartCodePoint));
      if (TextUtils.isEmpty(sourceText) || TextUtils.isEmpty(rowText)) {
         return new RowSourceMatch(safeFallbackStart, rowCodePointCount, this.offsetUtf16ByCodePointsSafely(sourceText, safeFallbackStart + rowCodePointCount));
      } else {
         int safeSearchStart = Math.max(0, Math.min(sourceText.length(), searchStartUtf16));
         int matchStartUtf16 = -1;
         int matchEndUtf16 = -1;

         for(int candidate = safeSearchStart; candidate < sourceText.length(); candidate += Character.charCount(sourceText.codePointAt(candidate))) {
            int end = this.resolveFlexibleRowTextEndUtf16(sourceText, rowText, candidate);
            if (end >= 0) {
               matchStartUtf16 = candidate;
               matchEndUtf16 = end;
               break;
            }
         }

         if (matchStartUtf16 < 0 && safeSearchStart > 0) {
            for(int candidate = 0; candidate < safeSearchStart && candidate < sourceText.length(); candidate += Character.charCount(sourceText.codePointAt(candidate))) {
               int end = this.resolveFlexibleRowTextEndUtf16(sourceText, rowText, candidate);
               if (end >= 0) {
                  matchStartUtf16 = candidate;
                  matchEndUtf16 = end;
                  break;
               }
            }
         }

         if (matchStartUtf16 >= 0 && matchEndUtf16 >= matchStartUtf16) {
            return new RowSourceMatch(sourceText.codePointCount(0, matchStartUtf16), rowCodePointCount, matchEndUtf16);
         } else {
            return new RowSourceMatch(safeFallbackStart, rowCodePointCount, this.offsetUtf16ByCodePointsSafely(sourceText, safeFallbackStart + rowCodePointCount));
         }
      }
   }

   private int resolveFlexibleRowTextEndUtf16(@NonNull String sourceText, @NonNull String rowText, int sourceStartUtf16) {
      int sourceIndex = sourceStartUtf16;
      int rowIndex = 0;

      while(rowIndex < rowText.length()) {
         int rowCp = rowText.codePointAt(rowIndex);
         if (this.isLineEdgeWhitespace(rowCp)) {
            if (sourceIndex >= sourceText.length()) {
               return -1;
            }

            int sourceCp = sourceText.codePointAt(sourceIndex);
            if (!this.isLineEdgeWhitespace(sourceCp)) {
               return -1;
            }

            do {
               sourceIndex += Character.charCount(sourceText.codePointAt(sourceIndex));
            } while(sourceIndex < sourceText.length() && this.isLineEdgeWhitespace(sourceText.codePointAt(sourceIndex)));

            do {
               rowIndex += Character.charCount(rowText.codePointAt(rowIndex));
            } while(rowIndex < rowText.length() && this.isLineEdgeWhitespace(rowText.codePointAt(rowIndex)));
         } else {
            if (sourceIndex >= sourceText.length()) {
               return -1;
            }

            int sourceCp = sourceText.codePointAt(sourceIndex);
            if (sourceCp != rowCp) {
               return -1;
            }

            sourceIndex += Character.charCount(sourceCp);
            rowIndex += Character.charCount(rowCp);
         }
      }

      return sourceIndex;
   }

   private int offsetUtf16ByCodePointsSafely(@NonNull String text, int targetCodePoint) {
      int safeTarget = Math.max(0, Math.min(text.codePointCount(0, text.length()), targetCodePoint));
      return text.offsetByCodePoints(0, safeTarget);
   }

   private float resolveRowAvailableWidthPx() {
      int widthPx = this.lastWrapWidthPx;
      if (widthPx <= 0) {
         widthPx = this.getWidth() - this.getPaddingLeft() - this.getPaddingRight();
      }

      if (widthPx <= 0) {
         widthPx = Math.round((float)this.getResources().getDisplayMetrics().widthPixels * 0.76F);
      }

      return (float)Math.max(1, widthPx);
   }

   private long parseTimestampMs(@Nullable String hourPart, @Nullable String minutePart, @Nullable String secondPart, @Nullable String fracPart) {
      if (!TextUtils.isEmpty(minutePart) && !TextUtils.isEmpty(secondPart)) {
         try {
            int hours = 0;
            if (!TextUtils.isEmpty(hourPart)) {
               hours = Integer.parseInt(hourPart);
            }

            int minutes = Integer.parseInt(minutePart);
            int seconds = Integer.parseInt(secondPart);
            int millis = 0;
            if (!TextUtils.isEmpty(fracPart)) {
               String frac = fracPart.trim();
               if (frac.length() == 1) {
                  millis = Integer.parseInt(frac) * 100;
               } else if (frac.length() == 2) {
                  millis = Integer.parseInt(frac) * 10;
               } else {
                  millis = Integer.parseInt(frac.substring(0, 3));
               }
            }

            return hours >= 0 && minutes >= 0 && seconds >= 0 && seconds < 60 ? (long)hours * 3600000L + (long)minutes * 60000L + (long)seconds * 1000L + (long)millis : -1L;
         } catch (Throwable var10) {
            return -1L;
         }
      } else {
         return -1L;
      }
   }

   private float dpF(float value) {
      return TypedValue.applyDimension(1, value, this.getResources().getDisplayMetrics());
   }

   private float sp(float value) {
      return TypedValue.applyDimension(2, value, this.getResources().getDisplayMetrics());
   }

   private boolean shouldDisableBlurForContent(@Nullable String source, @NonNull ParsedLyricsData parsed) {
      if (!parsed.timedLines.isEmpty()) {
         return false;
      } else {
         return parsed.plainLines.isEmpty() ? true : this.isStatusOnlyLyricsContent(source, parsed);
      }
   }

   private boolean shouldAllowManualScrollForParsedContent(@Nullable String source, @NonNull ParsedLyricsData parsed) {
      if (!parsed.timedLines.isEmpty()) {
         return true;
      } else if (parsed.plainLines.isEmpty()) {
         return false;
      } else {
         return !this.isStatusOnlyLyricsContent(source, parsed);
      }
   }

   private boolean isStatusOnlyLyricsContent(@Nullable String source, @NonNull ParsedLyricsData parsed) {
      String candidate = !TextUtils.isEmpty(source) ? source : this.joinPlainLines(parsed.plainLines);
      if (TextUtils.isEmpty(candidate)) {
         return true;
      } else {
         String normalized = candidate.trim();
         if (TextUtils.isEmpty(normalized)) {
            return true;
         } else {
            String compact = normalized.replace('…', '.').replace('：', ':').replace(" ", "").toLowerCase(Locale.ROOT);
            return compact.contains("暂无歌词") || compact.contains("无歌词") || compact.contains("未找到歌词") || compact.contains("无法获取") || compact.contains("无法获取歌词") || compact.contains("获取失败") || compact.contains("无法加载歌词") || compact.contains("歌词获取失败") || compact.contains("正在获取") || compact.contains("正在获取歌词") || compact.contains("正在读取歌词") || compact.contains("正在读取标签歌词") || compact.contains("正在加载歌词") || compact.contains("正在加载") || compact.contains("加载歌词") || compact.contains("nolyrics") || compact.contains("lyricsunavailable") || compact.contains("loadinglyrics") || compact.contains("fetchinglyrics") || compact.contains("unabletofetchlyrics") || compact.contains("unabletoloadlyrics") || compact.equals("loading") || compact.equals("fetching");
         }
      }
   }

   @NonNull
   private String joinPlainLines(@NonNull List<String> lines) {
      if (lines.isEmpty()) {
         return "";
      } else {
         StringBuilder builder = new StringBuilder();

         for(int i = 0; i < lines.size(); ++i) {
            String line = (String)lines.get(i);
            if (!TextUtils.isEmpty(line)) {
               if (builder.length() > 0) {
                  builder.append('\n');
               }

               builder.append(line);
            }
         }

         return builder.toString();
      }
   }

   private boolean shouldHandleLyricsTouch() {
      return this.isEnabled() && this.tickerEnabled && this.manualScrollAllowedForCurrentContent && !this.rowHolders.isEmpty() && this.getWidth() > 0 && this.getHeight() > 0;
   }

   static {
	      NON_LYRIC_HEAD_KEYWORDS = new String[]{AppStrings.get(string.salam_text_0308_df99cc), AppStrings.get(string.salam_text_0309_fc027b), AppStrings.get(string.salam_text_0310_2c7a29), "lyrics", "lyricist", AppStrings.get(string.salam_text_0311_0a82dc), AppStrings.get(string.salam_text_0312_779e67), "composer", "compose", AppStrings.get(string.salam_text_0313_90ea0c), "arranger", "arrangement", "调教", "民乐配器", AppStrings.get(string.salam_text_0298_b1c7f3), AppStrings.get(string.salam_text_0314_3c0adc), "vocal", "vocals", AppStrings.get(string.salam_text_0315_7d3944), AppStrings.get(string.salam_text_0316_2ef641), "producer", "prod", AppStrings.get(string.salam_text_0317_ccdf37), "executiveproducer", AppStrings.get(string.salam_text_0318_a04e9e), "mix", "mixing", AppStrings.get(string.salam_text_0319_104cf2), "master", "mastering", AppStrings.get(string.salam_text_0320_3ba60a), "recording", "engineer", AppStrings.get(string.salam_text_0321_047643), AppStrings.get(string.salam_text_0322_47f586), "chorus", "harmony", AppStrings.get(string.salam_text_0323_b29f73), "vocalproducer", AppStrings.get(string.salam_text_0324_3ceb46), "guitar", AppStrings.get(string.salam_text_0325_41b2e9), "bass", AppStrings.get(string.salam_text_0326_11edfb), "drum", "drums", AppStrings.get(string.salam_text_0327_e2766f), "keyboard", AppStrings.get(string.salam_text_0328_c35530), "piano", AppStrings.get(string.salam_text_0329_1011c4), "violin", "strings", "古筝", "尺八", AppStrings.get(string.salam_text_0330_707895), AppStrings.get(string.salam_text_0331_dbe657), AppStrings.get(string.salam_text_0332_a37cdc), "band", "orchestra", "Presented by", "Mixedandmasteredby", AppStrings.get(string.salam_text_0333_398e83), AppStrings.get(string.salam_text_0334_687c35), AppStrings.get(string.salam_text_0335_b465d4), AppStrings.get(string.salam_text_0336_fa4e33)};
      NON_LYRIC_PHRASE_KEYWORDS = new String[]{"instrumental", "intro", "interlude", "outro", AppStrings.get(string.salam_text_0337_9c1f7e), AppStrings.get(string.salam_text_0338_723314), AppStrings.get(string.salam_text_0339_09a0cf), AppStrings.get(string.salam_text_0340_cffecb), AppStrings.get(string.salam_text_0341_4daf15), AppStrings.get(string.salam_text_0342_bca467)};
   }

   private static final class TimedLine {
      final long timeMs;
      @NonNull
      final String text;
      final boolean prepCountdown;
      final long prepTargetTimeMs;
      @Nullable
      final KaraokeTimeline karaokeTimeline;

      TimedLine(long timeMs, @NonNull String text) {
         this(timeMs, text, false, -1L, (KaraokeTimeline)null);
      }

      TimedLine(long timeMs, @NonNull String text, boolean prepCountdown, long prepTargetTimeMs) {
         this(timeMs, text, prepCountdown, prepTargetTimeMs, (KaraokeTimeline)null);
      }

      TimedLine(long timeMs, @NonNull String text, boolean prepCountdown, long prepTargetTimeMs, @Nullable KaraokeTimeline karaokeTimeline) {
         this.timeMs = timeMs;
         this.text = text;
         this.prepCountdown = prepCountdown;
         this.prepTargetTimeMs = prepTargetTimeMs;
         this.karaokeTimeline = karaokeTimeline;
      }
   }

   private static final class KaraokeTimeline {
      @NonNull
      final long[] tokenTimeMs;
      /** End of each token's own sung duration, or null when the lyrics only carry word starts. */
      @Nullable
      final long[] tokenEndTimeMs;
      @NonNull
      final int[] tokenStartCodePoint;
      @NonNull
      final int[] tokenEndCodePoint;
      @NonNull
      final int[] tokenVisibleCodePointCount;
      @NonNull
      final int[] codePointVisibleOrdinalInToken;
      final long averageGlyphIntervalMs;
      /**
       * Where the last word ends when the lyrics say so (a held last note); -1 when they do not.
       * Kept before the next line's start once the lines are known.
       */
      long terminalEndMs = -1L;

      KaraokeTimeline(@NonNull long[] tokenTimeMs, @Nullable long[] tokenEndTimeMs, @NonNull int[] tokenStartCodePoint, @NonNull int[] tokenEndCodePoint, @NonNull int[] tokenVisibleCodePointCount, @NonNull int[] codePointVisibleOrdinalInToken, long averageGlyphIntervalMs) {
         this.tokenTimeMs = tokenTimeMs;
         this.tokenEndTimeMs = tokenEndTimeMs;
         this.tokenStartCodePoint = tokenStartCodePoint;
         this.tokenEndCodePoint = tokenEndCodePoint;
         this.tokenVisibleCodePointCount = tokenVisibleCodePointCount;
         this.codePointVisibleOrdinalInToken = codePointVisibleOrdinalInToken;
         this.averageGlyphIntervalMs = Math.max(1L, averageGlyphIntervalMs);
      }

      int resolveVisibleOrdinalInToken(int codePointIndex) {
         return codePointIndex >= 0 && codePointIndex < this.codePointVisibleOrdinalInToken.length ? this.codePointVisibleOrdinalInToken[codePointIndex] : -1;
      }
   }

   private static final class TimedTextToken {
      final long timeMs;
      final int order;
      @NonNull
      final String text;
      final boolean nonLyric;
      @Nullable
      final KaraokeTimeline karaokeTimeline;
      @Nullable
      final String performerMarker;

      TimedTextToken(long timeMs,
                     int order,
                     @NonNull String text,
                     boolean nonLyric,
                     @Nullable KaraokeTimeline karaokeTimeline,
                     @Nullable String performerMarker) {
         this.timeMs = timeMs;
         this.order = order;
         this.text = text;
         this.nonLyric = nonLyric;
         this.karaokeTimeline = karaokeTimeline;
         this.performerMarker = performerMarker;
      }
   }

   private static final class SourceGroup {
      final long timeMs;
      final int sourceIndex;
      final int firstMainRowIndex;
      final int mainRowCount;
      final int firstTranslationRowIndex;
      final int translationRowCount;
      final int firstRowIndex;
      final int lastRowIndex;
      float topYInTrack;
      final boolean prepCountdown;
      final long prepTargetTimeMs;
      float prepRevealVisualProgress = Float.NaN;
      float geometryControlScale = Float.NaN;
      float geometryPrepReveal = Float.NaN;
      float presentationScale = Float.NaN;
      long geometryTranslationVersion = Long.MIN_VALUE;
      int geometryTopPx, geometryHeightPx, geometrySentenceGapPx;

      SourceGroup(long timeMs, int sourceIndex, int firstMainRowIndex, int mainRowCount, int firstTranslationRowIndex, int translationRowCount, int firstRowIndex, int lastRowIndex, float topYInTrack, boolean prepCountdown, long prepTargetTimeMs) {
         this.timeMs = timeMs;
         this.sourceIndex = sourceIndex;
         this.firstMainRowIndex = firstMainRowIndex;
         this.mainRowCount = mainRowCount;
         this.firstTranslationRowIndex = firstTranslationRowIndex;
         this.translationRowCount = translationRowCount;
         this.firstRowIndex = firstRowIndex;
         this.lastRowIndex = lastRowIndex;
         this.topYInTrack = topYInTrack;
         this.prepCountdown = prepCountdown;
         this.prepTargetTimeMs = prepTargetTimeMs;
      }
   }

   private static final class CollapsedKaraokeSpan {
      final int anchorIndex;
      final int lastSkippedIndex;
      final int targetIndex;
      final long scrollStartMs;
      final long targetTimeMs;
      final long endTimeMs;

      CollapsedKaraokeSpan(int anchorIndex, int lastSkippedIndex, int targetIndex, long scrollStartMs, long targetTimeMs, long endTimeMs) {
         this.anchorIndex = anchorIndex;
         this.lastSkippedIndex = lastSkippedIndex;
         this.targetIndex = targetIndex;
         this.scrollStartMs = scrollStartMs;
         this.targetTimeMs = targetTimeMs;
         this.endTimeMs = endTimeMs;
      }
   }

   private static final class RowHolder {
      final int sourceIndex;
      int top;
      int bottom;
      float baseAlphaWithoutEdgeFade = 1.0F;
      /** Skipped by refreshRowAlphaState while away from the viewport. */
      boolean baseStateStale;
      /** 上一次这一行是可见的（迟滞用）：亮起门槛比熄灭门槛高。 */
      boolean rowVisibleHysteresis;
      final boolean translation;
      final boolean prepCountdown;
      final long prepTargetTimeMs;
      final int lineCodePointStart;
      final int lineCodePointCount;
      @NonNull
      final CharRowFrame row;
      int lagAnimationToken;
      int lagReleaseOwnerToken = Integer.MIN_VALUE;
      int lagHandoffOwnerToken = Integer.MIN_VALUE;
      float lagHandoffStartY;
      boolean lagReleaseRunning;
      @Nullable
      ValueAnimator lagReleaseAnimator;
      @Nullable
      int[] translationRainbowPaletteIndices;
      int translationRainbowPaletteLength = -1;
      int translationRainbowBase = Integer.MIN_VALUE;
      int translationRainbowSourceIndex = Integer.MIN_VALUE;
      int translationRainbowLineStart = Integer.MIN_VALUE;
      int translationRainbowVisibleCount = Integer.MIN_VALUE;

      RowHolder(int sourceIndex, int top, int bottom, boolean translation, boolean prepCountdown, long prepTargetTimeMs, int lineCodePointStart, int lineCodePointCount, @NonNull CharRowFrame row) {
         this.sourceIndex = sourceIndex;
         this.top = top;
         this.bottom = bottom;
         this.translation = translation;
         this.prepCountdown = prepCountdown;
         this.prepTargetTimeMs = prepTargetTimeMs;
         this.lineCodePointStart = lineCodePointStart;
         this.lineCodePointCount = lineCodePointCount;
         this.row = row;
      }
   }

   private static final class RowSourceMatch {
      final int startCodePoint;
      final int codePointCount;
      final int nextSearchUtf16;

      RowSourceMatch(int startCodePoint, int codePointCount, int nextSearchUtf16) {
         this.startCodePoint = startCodePoint;
         this.codePointCount = codePointCount;
         this.nextSearchUtf16 = nextSearchUtf16;
      }
   }

   private static final class ParsedLyricsData {
      @NonNull
      final List<TimedLine> timedLines;
      @NonNull
      final List<TimedLine> timedNonLyricLines;
      @NonNull
      final List<String> timedTranslations;
      @NonNull
      final List<KaraokeTimeline> timedTranslationTimelines;
      @NonNull
      final List<String> plainLines;
      @NonNull
      final List<String> plainTranslations;

      ParsedLyricsData(@NonNull List<TimedLine> timedLines,
                       @NonNull List<TimedLine> timedNonLyricLines,
                       @NonNull List<String> timedTranslations,
                       @NonNull List<KaraokeTimeline> timedTranslationTimelines,
                       @NonNull List<String> plainLines,
                       @NonNull List<String> plainTranslations) {
         this.timedLines = timedLines;
         this.timedNonLyricLines = timedNonLyricLines;
         this.timedTranslations = timedTranslations;
         this.timedTranslationTimelines = timedTranslationTimelines;
         this.plainLines = plainLines;
         this.plainTranslations = plainTranslations;
      }
   }

   private static final class LagSession {
      final int token;
      final int direction;
      final int targetSourceIndex;
      @NonNull
      final List<RowHolder> affectedRows;
      final float baseLag;
      float lastLagProgress;
      boolean releaseStarted;

      LagSession(int token, int direction, int targetSourceIndex, float baseLag) {
         this.token = token;
         this.direction = direction;
         this.targetSourceIndex = targetSourceIndex;
         this.affectedRows = new ArrayList<>();
         this.baseLag = baseLag;
         this.lastLagProgress = 0.0F;
         this.releaseStarted = false;
      }

      void replaceAffectedRows(@NonNull List<RowHolder> rows) {
         this.affectedRows.clear();
         this.affectedRows.addAll(rows);
      }
   }

   /**
    * Holds the lyric rows and the pressed-row card. The ticker measures and places every child
    * itself (layoutDynamicRowsIfPossible, layoutPressedRowCardForSource). A plain FrameLayout
    * pass first laid each row out at its LayoutParams size and the ticker then moved it back, so
    * every track height change (each line switch, translation toggle and prep reveal frame)
    * resized, re-recorded and re-blurred all rows twice.
    */
   private static final class RowTrackLayout extends FrameLayout {
      RowTrackLayout(@NonNull Context context) {
         super(context);
      }

      @Override
      protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
         this.setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec));
      }

      @Override
      protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
      }
   }

   private static final class PressedRowCardView extends View {
      private final Paint fillPaint = com.lab.hv.util.AppFont.track(new Paint(1));
      private final float cornerRadiusPx;

      PressedRowCardView(@NonNull Context context, float cornerRadiusPx) {
         super(context);
         this.cornerRadiusPx = Math.max(0.0F, cornerRadiusPx);
         this.setWillNotDraw(false);
      }

      void setCardColor(int color) {
         if (this.fillPaint.getColor() != color) {
            this.fillPaint.setColor(color);
            this.invalidate();
         }
      }

      protected void onDraw(@NonNull Canvas canvas) {
         float width = (float)this.getWidth();
         float height = (float)this.getHeight();
         if (!(width <= 0.0F) && !(height <= 0.0F)) {
            if ((this.fillPaint.getColor() >>> 24 & 255) != 0) {
               canvas.drawRoundRect(0.0F, 0.0F, width, height, this.cornerRadiusPx, this.cornerRadiusPx, this.fillPaint);
            }
         }
      }
   }

   private static final class CharRowFrame extends FrameLayout {
      private static final Object ROW_BLUR_EFFECT_CACHE_LOCK = new Object();
      private static final SparseArray<RenderEffect> ROW_BLUR_EFFECT_CACHE = new SparseArray<>();
      private final float charTextPx;
      private final float weightStrengthPx;
      private final float prepDotWeightStrengthPx;
      private final float glyphEdgePaddingPx;
      private final float prepDotRestBlurPx;
      private final float blurRadiusQuantizePx;
      private final float karaokeScanFeatherPx;
      private final TextPaint glyphMeasurePaint;
      private final SPText rowTextView;
      /**
       * The row's glyph runs. They are drawn by the row itself (see {@link LyricGlyphRun}), not
       * as child views: one display list per row instead of a RenderNode, measure, layout and
       * record per glyph, with exactly what the per-glyph views drew.
       */
      private final ArrayList<LyricGlyphRun> charViews = new ArrayList<>();
      private final LyricGlyphRun.Paints glyphPaints = new LyricGlyphRun.Paints();
      /** Runs placed by the last child layout; any past the row's right edge are not drawn. */
      private int laidOutGlyphCount = 0;

      @NonNull
      private String currentRowText = "";
      @NonNull
      private int[] rowCodePoints = new int[0];
      @NonNull
      private int[] codePointTextStart = new int[0];
      @NonNull
      private float[] codePointLeftPx = new float[0];
      @NonNull
      private float[] codePointAdvancePx = new float[0];
      @NonNull
      private int[] glyphCodePointStart = new int[0];
      @NonNull
      private int[] glyphCodePointCount = new int[0];
      @NonNull
      private long[] glyphLiftStartTimeMs = new long[0];
      @NonNull
      private long[] glyphLiftNaturalDurationMs = new long[0];
      @NonNull
      private long[] glyphLiftNextStartGapMs = new long[0];
      /** When each code point of the line (local) starts to rise; Long.MAX_VALUE: never timed. */
      private long[] codePointLiftStartMs = new long[0];
      /** How long after its run's start the run's last letter starts (letter-by-letter rise). */
      private long[] glyphLiftLetterSpreadMs = new long[0];
      private float[] letterLiftScratchPx = new float[8];
      private int visibleCharCount = 0;
      private int visibleGlyphCount = 0;
      private boolean prepDotsMode = false;
      private boolean karaokeMode = false;
      private boolean hasLastPlainVisualState;
      private boolean lastPlainVisualActive;
      private int lastPlainVisualColor;
      private boolean lastPlainVisualUseHdr;
      private long lastPlainVisualHdrColor;
      private float lastPlainVisualBlurPx = Float.NaN;
      private int rowRainbowRevision;
      private int lastPlainVisualRainbowRevision;
      private boolean usingGlyphViews = false;
      private boolean glyphViewsPrimed = false;
      private float currentBlurRadiusPx = 0.0F;
      private int currentSolidColor = -15066598;
      @Nullable
      private int[] rowRainbowPalette = null;
      private int rowRainbowStart = 0;
      private boolean rowRainbowActive = false;
      private boolean rowRainbowPerChar = true;
      /** Optional per-visible-character palette indices (translation mapped onto the main line). */
      @Nullable
      private int[] rowRainbowPaletteIndices = null;
      private int visibleCodePointCount = 0;
      private int[] perLetterRainbowColorScratch = new int[8];
      private float[] perLetterRainbowStartScratch = new float[8];
      private float[] perLetterRainbowEndScratch = new float[8];
      @NonNull
      private int[] codePointVisibleOrdinal = new int[0];
      private boolean currentUseHdrColor = false;
      private long currentHdrColor = 0L;
      @Nullable
      private KaraokeTimeline lastKaraokeTimeline = null;
      private int lastKaraokeLineStart = Integer.MIN_VALUE;
      private int lastKaraokeLineCount = Integer.MIN_VALUE;
      private long lastKaraokePositionMs = Long.MIN_VALUE;
      private long lastKaraokeLiftPositionMs = Long.MIN_VALUE;
      private int lastKaraokeRevealColor = 0;
      private int lastKaraokePendingColor = 0;
      private boolean lastKaraokeUseHdrHighlight = false;
      private long lastKaraokeRevealHdrColor = 0L;
      private long lastKaraokePendingHdrColor = 0L;
      private float lastKaraokeBlurRadiusPx = -1.0F;
      @Nullable
      private KaraokeTimeline glyphRunKaraokeTimeline = null;
      private int glyphRunLineStart = Integer.MIN_VALUE;
      private int glyphRunLineCount = Integer.MIN_VALUE;
      private float contentPresentationScale = 1.0F;
      private float karaokeGlyphRestOffsetPx = 0.0F;
      private float karaokeGlyphLongNoteExtraLiftPx = 0.0F;
      private float karaokeGlyphLongNoteBouncePx = 0.0F;
      private float karaokeGlyphLongNoteGlowInnerRadiusPx = 0.0F;
      private float karaokeGlyphLongNoteGlowOuterRadiusPx = 0.0F;
      private float pressedFeedbackProgress = 0.0F;
      private float pressedContentSinkPx = 0.0F;
      private float blurBoundsOverflowPx = 0.0F;
      private float appliedGlyphSoftwareBlurRadiusPx = Float.NaN;
      private float appliedRowRenderBlurRadiusPx = Float.NaN;
      @Nullable
      private RenderEffect rowBlurEffect;
      @Nullable
      private RenderNode rowBlurNode;
      private boolean childLayoutDirty = true;
      private int lastChildLayoutWidth = -1;
      private int lastChildLayoutHeight = -1;
      private boolean lastChildLayoutGlyphMode = false;
      private float lastChildLayoutScale = Float.NaN;
      private float lastChildLayoutPressedProgress = Float.NaN;
      private float lastChildLayoutOverflowPx = Float.NaN;
      private boolean prepDotsProgressActive = false;
      private float lastPrepDotsFinalStageProgress = -1.0F;
      private float lastPrepDotsPhaseBase = 0.0F;

      CharRowFrame(@NonNull Context context, float charTextPx, float weightStrengthPx, @Nullable android.graphics.Typeface typeface, float glyphEdgePaddingPx, float prepDotRestBlurPx, float blurRadiusQuantizePx) {
         super(context);
         this.charTextPx = charTextPx;
         this.weightStrengthPx = weightStrengthPx;
         this.prepDotWeightStrengthPx = Math.max(0.0F, weightStrengthPx * 0.25F);
         this.glyphEdgePaddingPx = glyphEdgePaddingPx;
         this.prepDotRestBlurPx = prepDotRestBlurPx;
         this.blurRadiusQuantizePx = blurRadiusQuantizePx;
         this.karaokeScanFeatherPx = Math.max(1.0F, charTextPx * 0.82F);
         this.glyphMeasurePaint = com.lab.hv.util.AppFont.track(new TextPaint(1));
         this.glyphMeasurePaint.setTextSize(charTextPx);
         this.glyphMeasurePaint.setTypeface(typeface);
         this.glyphPaints.setTypeface(typeface);
         this.setClipChildren(false);
         this.setClipToPadding(false);
         this.rowTextView = new SPText(context);
         this.rowTextView.setTextSizePx(charTextPx);
         this.rowTextView.setWeightStrengthPx(weightStrengthPx);
         this.rowTextView.setFontTypeface(typeface);
         this.rowTextView.setEdgePaddingPx(glyphEdgePaddingPx);
         this.rowTextView.setVisibility(8);
         this.addView(this.rowTextView, new FrameLayout.LayoutParams(-2, -2));
      }

      @Override
      public boolean hasOverlappingRendering() {
         return false;
      }

      @Override
      protected void dispatchDraw(@NonNull Canvas canvas) {
         RenderEffect blur = this.rowBlurEffect;
         if (blur != null && VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated()) {
            // The row's content goes through a node carrying the blur; the row itself is a layer
            // while blurred (see applyRowRenderEffectBlur), so the blurred result is kept.
            RenderNode node = this.rowBlurNode;
            if (node == null) {
               node = new RenderNode("LyricRowBlur");
               this.rowBlurNode = node;
            }
            int width = this.getWidth();
            int height = this.getHeight();
            node.setPosition(0, 0, width, height);
            node.setRenderEffect(blur);
            RecordingCanvas recording = node.beginRecording(width, height);
            try {
               this.drawRowContent(recording);
            } finally {
               node.endRecording();
            }
            canvas.drawRenderNode(node);
            return;
         }
         this.drawRowContent(canvas);
      }

      private void drawRowContent(@NonNull Canvas canvas) {
         super.dispatchDraw(canvas);
         if (this.usingGlyphViews) {
            // In child order, as the glyph views were drawn: each run's glow under its own text.
            int count = Math.min(this.laidOutGlyphCount, Math.min(this.visibleGlyphCount, this.charViews.size()));
            for(int i = 0; i < count; ++i) {
               ((LyricGlyphRun)this.charViews.get(i)).draw(canvas);
            }
         }
      }

      // The ticker positions and fades rows through setTranslationY/setAlpha (lag, edge fade,
      // source alpha). The entrance cascade adds its own offset and fade on top here, so neither
      // overwrites the other; the getters keep returning the ticker's own values.
      private float layoutTranslationY;
      private float layoutAlpha = 1.0F;
      private float presentationOffsetY;
      private float presentationAlpha = 1.0F;
      // View.setTranslationY skips the write when the value equals getTranslationY(); while it
      // runs, the getter must report what the RenderNode really holds.
      private boolean applyingRenderTranslation;

      @Override
      public void setTranslationY(float translationY) {
         this.layoutTranslationY = translationY;
         this.applyRenderTranslation(translationY + this.presentationOffsetY);
      }

      @Override
      public float getTranslationY() {
         return this.applyingRenderTranslation ? super.getTranslationY() : this.layoutTranslationY;
      }

      private void applyRenderTranslation(float value) {
         this.applyingRenderTranslation = true;
         try {
            super.setTranslationY(value);
         } finally {
            this.applyingRenderTranslation = false;
         }
      }

      @Override
      public void setAlpha(float alpha) {
         this.layoutAlpha = alpha;
         super.setAlpha(alpha * this.presentationAlpha);
      }

      @Override
      public float getAlpha() {
         return this.layoutAlpha;
      }

      void setPresentationTransform(float offsetY, float alpha) {
         // 入场级联的位移也落在整像素上：位移动画本身是连续的，但每一帧的字形位置如果不是整数，
         // 字形就要重新做一次次像素定位，进播放页的那半秒里整块歌词会"颤"。
         float pixelOffsetY = Math.round(offsetY);
         if (Math.abs(this.presentationOffsetY - pixelOffsetY) < 0.01F && Math.abs(this.presentationAlpha - alpha) < 0.001F) {
            return;
         }

         this.presentationOffsetY = pixelOffsetY;
         this.presentationAlpha = alpha;
         this.applyRenderTranslation(this.layoutTranslationY + pixelOffsetY);
         super.setAlpha(this.layoutAlpha * alpha);
      }

      void setPrepDotsMode(boolean enabled) {
         if (this.prepDotsMode != enabled) {
            this.prepDotsMode = enabled;
            this.clearPrepDotsProgressState();
            this.applyGlyphWeightMode();
            this.rowTextView.setWeightStrengthPx(this.prepDotsMode ? this.prepDotWeightStrengthPx : this.weightStrengthPx);
            if (this.prepDotsMode) {
               this.primeGlyphViewsIfNeeded();
               this.ensureGlyphViewsForCurrentRow();
            } else {
               this.resetGlyphTransforms();
               // 关掉预排三点必须把字重也换回来：开启时 applyGlyphWeightMode 把每个字形都设成了
               // 点形态的细字重，这里以前只在"非字形模式"才间接恢复，字形模式下这行字会一直
               // 偏细，看起来像整行糊了一层。
               this.applyGlyphWeightMode();
               if (!this.usingGlyphViews && this.visibleCharCount > 0) {
                  this.ensureGlyphViewsForCurrentRow();
               }
            }

            this.syncUniformBlurState();
         }
      }

      void setRowText(@NonNull String rowText) {
         this.currentRowText = rowText;
         this.clearPrepDotsProgressState();
         this.rowTextView.setTextContent(rowText);
         if (!this.prepDotsMode) {
            this.resetGlyphTransforms();
         }

         this.karaokeMode = false;
         this.hasLastPlainVisualState = false;
         this.usingGlyphViews = false;
         this.glyphViewsPrimed = false;
         this.rowCodePoints = rowText.codePoints().toArray();
         int[] ordinals = this.ensureIntCapacity(this.codePointVisibleOrdinal, Math.max(1, this.rowCodePoints.length));
         int visibleOrdinal = 0;
         for (int i = 0; i < this.rowCodePoints.length; ++i) {
            int cp = this.rowCodePoints[i];
            boolean visible = !Character.isWhitespace(cp) && !Character.isSpaceChar(cp);
            ordinals[i] = visibleOrdinal;
            if (visible) ++visibleOrdinal;
         }
         this.codePointVisibleOrdinal = ordinals;
         this.visibleCodePointCount = visibleOrdinal;
         this.rowRainbowPalette = null;
         this.rowRainbowPaletteIndices = null;
         this.rowRainbowActive = false;
         this.rowRainbowStart = 0;
         this.rowRainbowPerChar = true;
         this.visibleCharCount = this.rowCodePoints.length;
         this.visibleGlyphCount = 0;
         this.glyphRunKaraokeTimeline = null;
         this.glyphRunLineStart = Integer.MIN_VALUE;
         this.glyphRunLineCount = Integer.MIN_VALUE;
         this.rebuildCodePointMetrics();
         this.markChildLayoutDirty();
         this.lastKaraokeTimeline = null;
         this.lastKaraokeLineStart = Integer.MIN_VALUE;
         this.lastKaraokeLineCount = Integer.MIN_VALUE;
         this.lastKaraokePositionMs = Long.MIN_VALUE;
         this.lastKaraokeLiftPositionMs = Long.MIN_VALUE;
         this.lastKaraokeUseHdrHighlight = false;
         this.primeGlyphViewsIfNeeded();
         this.ensureGlyphViewsForCurrentRow();
         this.applyPendingKaraokeGlyphLift();
         this.syncUniformBlurState();
      }

      void setKaraokeGlyphPresentationPx(float restOffsetPx,
                                         float longNoteExtraLiftPx,
                                         float longNoteBouncePx,
                                         float longNoteGlowInnerRadiusPx,
                                         float longNoteGlowOuterRadiusPx) {
         float safeRestOffsetPx = Math.max(0.0F, restOffsetPx);
         float safeExtraLiftPx = Math.max(0.0F, longNoteExtraLiftPx);
         float safeBouncePx = Math.max(0.0F, longNoteBouncePx);
         float safeGlowInnerRadiusPx = Math.max(0.0F, longNoteGlowInnerRadiusPx);
         float safeGlowOuterRadiusPx = Math.max(safeGlowInnerRadiusPx, longNoteGlowOuterRadiusPx);
         if (!(Math.abs(this.karaokeGlyphRestOffsetPx - safeRestOffsetPx) < 0.001F)
               || !(Math.abs(this.karaokeGlyphLongNoteExtraLiftPx - safeExtraLiftPx) < 0.001F)
               || !(Math.abs(this.karaokeGlyphLongNoteBouncePx - safeBouncePx) < 0.001F)
               || !(Math.abs(this.karaokeGlyphLongNoteGlowInnerRadiusPx - safeGlowInnerRadiusPx) < 0.001F)
               || !(Math.abs(this.karaokeGlyphLongNoteGlowOuterRadiusPx - safeGlowOuterRadiusPx) < 0.001F)) {
            this.karaokeGlyphRestOffsetPx = safeRestOffsetPx;
            this.karaokeGlyphLongNoteExtraLiftPx = safeExtraLiftPx;
            this.karaokeGlyphLongNoteBouncePx = safeBouncePx;
            this.karaokeGlyphLongNoteGlowInnerRadiusPx = safeGlowInnerRadiusPx;
            this.karaokeGlyphLongNoteGlowOuterRadiusPx = safeGlowOuterRadiusPx;
            this.lastKaraokePositionMs = Long.MIN_VALUE;
            this.lastKaraokeLiftPositionMs = Long.MIN_VALUE;
            this.applyPendingKaraokeGlyphLift();
            this.invalidate();
         }
      }

      private void applyPendingKaraokeGlyphLift() {
         this.rowTextView.setTranslationY(0.0F);
         this.rowTextView.setPresentationTranslationYPx(0.0F);
         for(int i = 0; i < this.charViews.size(); ++i) {
            LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
            glyph.setTranslationY(0.0F);
            glyph.setPresentationTranslationYPx(this.karaokeGlyphRestOffsetPx);
            glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
         }
      }

      void setContentPresentationScale(float scale) {
         float safeScale = Math.max(PASSED_SOURCE_MIN_SCALE, scale);
         // 0.5% 一档。4% 的聚焦放大原先是 0.1% 就更新一次，换行的几百毫秒里等于每一帧都：
         // 标脏布局 → 重新 layout 这一行所有字形子 view → invalidate 整行。每一帧的缩放还都
         // 不一样，字形于是每帧重新采样一次——看上去就是整块文字在抖。按 0.5% 台阶走，同样
         // 的放大只有八档，肉眼看是连续的。
         if (!(Math.abs(this.contentPresentationScale - safeScale) < 0.005F)) {
            this.contentPresentationScale = safeScale;
            this.markChildLayoutDirty();
            if (!this.usingGlyphViews) {
               this.rowTextView.setPresentationTextScale(this.contentPresentationScale);
            }

            for(int i = 0; i < this.charViews.size(); ++i) {
               ((LyricGlyphRun)this.charViews.get(i)).setPresentationTextScale(this.contentPresentationScale);
            }

            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.layoutChildrenForPresentationScale();
            }

            this.invalidate();
         }
      }

      void setPressedFeedbackProgress(float progress) {
         float safeProgress = this.clamp01(progress);
         if (!(Math.abs(this.pressedFeedbackProgress - safeProgress) < 0.001F)) {
            this.pressedFeedbackProgress = safeProgress;
            this.markChildLayoutDirty();
            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.layoutChildrenForPresentationScale();
            }

            this.invalidate();
         }
      }

      void setPressedContentSinkPx(float sinkPx) {
         float safeSink = Math.max(0.0F, sinkPx);
         if (!(Math.abs(this.pressedContentSinkPx - safeSink) < 0.01F)) {
            this.pressedContentSinkPx = safeSink;
            this.markChildLayoutDirty();
            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.layoutChildrenForPresentationScale();
            }

         }
      }

      void setBlurBoundsOverflowPx(float overflowPx) {
         float safeOverflow = Math.max(0.0F, overflowPx);
         if (!(Math.abs(this.blurBoundsOverflowPx - safeOverflow) < 0.01F)) {
            this.blurBoundsOverflowPx = safeOverflow;
            this.markChildLayoutDirty();
            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.layoutChildrenForPresentationScale();
            }

            this.invalidate();
         }
      }

      float getContentVisualLeftPx() {
         if (!this.usingGlyphViews) {
            return Math.max(0.0F, (float)this.getLeft() + (float)this.rowTextView.getLeft() + this.rowTextView.getEdgePaddingPx() * this.contentPresentationScale);
         } else {
            float left = Float.POSITIVE_INFINITY;

            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
               if (child.getVisibility() == 0) {
                  left = Math.min(left, (float)this.getLeft() + (float)child.getLeft() + child.getEdgePaddingPx() * this.contentPresentationScale);
               }
            }

            return Float.isFinite(left) ? Math.max(0.0F, left) : 0.0F;
         }
      }

      float getContentVisualRightPx() {
         if (!this.usingGlyphViews) {
            float visualLeft = (float)this.getLeft() + (float)this.rowTextView.getLeft() + this.rowTextView.getEdgePaddingPx() * this.contentPresentationScale;
            return Math.max(visualLeft, visualLeft + this.rowTextView.getAdvanceWidthPx() * this.contentPresentationScale);
         } else {
            float right = Float.NEGATIVE_INFINITY;

            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
               if (child.getVisibility() == 0) {
                  float visualLeft = (float)this.getLeft() + (float)child.getLeft() + child.getEdgePaddingPx() * this.contentPresentationScale;
                  right = Math.max(right, visualLeft + child.getAdvanceWidthPx() * this.contentPresentationScale);
               }
            }

            return Float.isFinite(right) ? Math.max(0.0F, right) : 0.0F;
         }
      }

      void primeGlyphViewsIfNeeded() {
         if (!this.glyphViewsPrimed) {
            this.applyDefaultGlyphRuns();
            this.glyphViewsPrimed = true;
         }
      }

      private void rebuildCodePointMetrics() {
         int count = this.visibleCharCount;
         this.codePointTextStart = this.ensureIntCapacity(this.codePointTextStart, count + 1);
         this.codePointLeftPx = this.ensureFloatCapacity(this.codePointLeftPx, count);
         this.codePointAdvancePx = this.ensureFloatCapacity(this.codePointAdvancePx, count);
         int utf16Cursor = 0;

         for(int i = 0; i < count; ++i) {
            this.codePointTextStart[i] = utf16Cursor;
            utf16Cursor += Character.charCount(this.rowCodePoints[i]);
         }

         this.codePointTextStart[count] = utf16Cursor;

         float left = 0f;
         for(int i = 0; i < count; ++i) {
            int end = this.codePointTextStart[i + 1];
            this.codePointLeftPx[i] = left;
            float right = this.glyphMeasurePaint.measureText(this.currentRowText, 0, end);
            this.codePointAdvancePx[i] = Math.max(0.0F, right - left);
            left = right;
         }

      }

      private void applyDefaultGlyphRuns() {
         this.applyGlyphRunsToViews(this.rebuildLanguageAwareGlyphRuns());
         this.clearKaraokeGlyphLiftTimings();
         this.glyphRunKaraokeTimeline = null;
         this.glyphRunLineStart = Integer.MIN_VALUE;
         this.glyphRunLineCount = Integer.MIN_VALUE;
      }

      private void clearKaraokeGlyphLiftTimings() {
         this.glyphLiftStartTimeMs = this.ensureLongCapacity(this.glyphLiftStartTimeMs, this.visibleGlyphCount);
         this.glyphLiftNaturalDurationMs = this.ensureLongCapacity(this.glyphLiftNaturalDurationMs, this.visibleGlyphCount);
         this.glyphLiftNextStartGapMs = this.ensureLongCapacity(this.glyphLiftNextStartGapMs, this.visibleGlyphCount);
         for(int glyphIndex = 0; glyphIndex < this.visibleGlyphCount; ++glyphIndex) {
            this.glyphLiftStartTimeMs[glyphIndex] = Long.MAX_VALUE;
            this.glyphLiftNaturalDurationMs[glyphIndex] = KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
            this.glyphLiftNextStartGapMs[glyphIndex] = Long.MIN_VALUE;
         }
      }

      private void configureKaraokeGlyphRuns(@NonNull KaraokeTimeline timeline, int lineCodePointStart, int lineCodePointCount) {
         this.primeGlyphViewsIfNeeded();
         if (this.glyphRunKaraokeTimeline == timeline && this.glyphRunLineStart == lineCodePointStart && this.glyphRunLineCount == lineCodePointCount) {
            return;
         }

         // Glyph runs depend only on the row text and were already built by setRowText ->
         // applyDefaultGlyphRuns(). Re-applying them here re-measured and re-laid out every
         // glyph child on the first karaoke frame of each line, which was a visible hitch on
         // fast lyric changes. Only the timing tables need the new timeline.
         this.rebuildKaraokeGlyphLiftTimings(timeline, lineCodePointStart, lineCodePointCount);
         this.glyphRunKaraokeTimeline = timeline;
         this.glyphRunLineStart = lineCodePointStart;
         this.glyphRunLineCount = lineCodePointCount;
      }

      private void rebuildKaraokeGlyphLiftTimings(@NonNull KaraokeTimeline timeline, int lineCodePointStart, int lineCodePointCount) {
         int glyphCount = this.visibleGlyphCount;
         this.glyphLiftStartTimeMs = this.ensureLongCapacity(this.glyphLiftStartTimeMs, glyphCount);
         this.glyphLiftNaturalDurationMs = this.ensureLongCapacity(this.glyphLiftNaturalDurationMs, glyphCount);
         this.glyphLiftNextStartGapMs = this.ensureLongCapacity(this.glyphLiftNextStartGapMs, glyphCount);
         int tokenCount = Math.min(
               Math.min(timeline.tokenTimeMs.length, timeline.tokenStartCodePoint.length),
               Math.min(timeline.tokenEndCodePoint.length, timeline.tokenVisibleCodePointCount.length)
         );
         int safeLineStart = Math.max(0, lineCodePointStart);
         int safeLineEnd = Math.max(safeLineStart, safeLineStart + Math.max(0, lineCodePointCount));
         this.codePointLiftStartMs = this.ensureLongCapacity(this.codePointLiftStartMs, this.visibleCharCount);
         java.util.Arrays.fill(this.codePointLiftStartMs, Long.MAX_VALUE);
         this.glyphLiftLetterSpreadMs = this.ensureLongCapacity(this.glyphLiftLetterSpreadMs, glyphCount);

         for(int glyphIndex = 0; glyphIndex < glyphCount; ++glyphIndex) {
            int localStart = glyphIndex < this.glyphCodePointStart.length ? Math.max(0, this.glyphCodePointStart[glyphIndex]) : glyphIndex;
            int localCount = glyphIndex < this.glyphCodePointCount.length ? Math.max(0, this.glyphCodePointCount[glyphIndex]) : 1;
            int localEnd = Math.min(this.visibleCharCount, localStart + localCount);
            double liftStartMs = Double.POSITIVE_INFINITY;
            double liftEndMs = Double.NEGATIVE_INFINITY;
            int tokenIndex = 0;

            for(int localCodePoint = localStart; localCodePoint < localEnd; ++localCodePoint) {
               int sourceCodePoint = safeLineStart + localCodePoint;
               if (sourceCodePoint >= safeLineEnd) {
                  break;
               }

               while(tokenIndex < tokenCount && timeline.tokenEndCodePoint[tokenIndex] <= sourceCodePoint) {
                  ++tokenIndex;
               }

               if (tokenIndex >= tokenCount || sourceCodePoint < timeline.tokenStartCodePoint[tokenIndex]) {
                  continue;
               }

               int visibleOrdinal = timeline.resolveVisibleOrdinalInToken(sourceCodePoint);
               int visibleCount = Math.max(0, timeline.tokenVisibleCodePointCount[tokenIndex]);
               if (visibleOrdinal < 0 || visibleCount <= 0) {
                  continue;
               }

               long tokenDurationMs = Math.max(1L, this.resolveTokenDurationMs(timeline, tokenIndex, tokenCount));
               double codePointDurationMs = (double)tokenDurationMs / (double)visibleCount;
               double codePointStartMs = (double)timeline.tokenTimeMs[tokenIndex] + codePointDurationMs * (double)visibleOrdinal;
               double codePointEndMs = codePointStartMs + codePointDurationMs;
               if (localCodePoint < this.codePointLiftStartMs.length) {
                  this.codePointLiftStartMs[localCodePoint] = (long)Math.floor(codePointStartMs);
               }
               liftStartMs = Math.min(liftStartMs, codePointStartMs);
               liftEndMs = Math.max(liftEndMs, codePointEndMs);
            }

            if (liftStartMs != Double.POSITIVE_INFINITY && liftEndMs != Double.NEGATIVE_INFINITY && liftEndMs > liftStartMs) {
               this.glyphLiftStartTimeMs[glyphIndex] = (long)Math.floor(liftStartMs);
               this.glyphLiftNaturalDurationMs[glyphIndex] = Math.max(1L, (long)Math.ceil(liftEndMs - liftStartMs));
               long spreadMs = 0L;
               for(int localCodePoint = localStart; localCodePoint < localEnd && localCodePoint < this.codePointLiftStartMs.length; ++localCodePoint) {
                  long codePointStart = this.codePointLiftStartMs[localCodePoint];
                  if (codePointStart != Long.MAX_VALUE) {
                     spreadMs = Math.max(spreadMs, codePointStart - this.glyphLiftStartTimeMs[glyphIndex]);
                  }
               }
               this.glyphLiftLetterSpreadMs[glyphIndex] = spreadMs;
            } else {
               this.glyphLiftStartTimeMs[glyphIndex] = Long.MAX_VALUE;
               this.glyphLiftNaturalDurationMs[glyphIndex] = KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
               this.glyphLiftLetterSpreadMs[glyphIndex] = 0L;
            }
         }

         for(int glyphIndex = 0; glyphIndex < glyphCount; ++glyphIndex) {
            long startTimeMs = this.glyphLiftStartTimeMs[glyphIndex];
            long nextStartTimeMs = Long.MAX_VALUE;
            for(int nextGlyphIndex = glyphIndex + 1; nextGlyphIndex < glyphCount; ++nextGlyphIndex) {
               long candidateStartTimeMs = this.glyphLiftStartTimeMs[nextGlyphIndex];
               if (candidateStartTimeMs != Long.MAX_VALUE) {
                  nextStartTimeMs = candidateStartTimeMs;
                  break;
               }
            }

            if (nextStartTimeMs == Long.MAX_VALUE) {
               int localStart = glyphIndex < this.glyphCodePointStart.length ? Math.max(0, this.glyphCodePointStart[glyphIndex]) : glyphIndex;
               int localCount = glyphIndex < this.glyphCodePointCount.length ? Math.max(0, this.glyphCodePointCount[glyphIndex]) : 1;
               int sourceCodePointEnd = safeLineStart + localStart + localCount;
               nextStartTimeMs = this.resolveNextKaraokeCodePointStartTimeMs(timeline, tokenCount, sourceCodePointEnd);
            }

            this.glyphLiftNextStartGapMs[glyphIndex] = startTimeMs != Long.MAX_VALUE
                  && nextStartTimeMs != Long.MAX_VALUE
                  && nextStartTimeMs > startTimeMs
                  ? nextStartTimeMs - startTimeMs
                  : Long.MIN_VALUE;
         }
      }

      private long resolveNextKaraokeCodePointStartTimeMs(@NonNull KaraokeTimeline timeline, int tokenCount, int sourceCodePointStart) {
         int codePointCount = timeline.codePointVisibleOrdinalInToken.length;
         int tokenIndex = 0;
         for(int sourceCodePoint = Math.max(0, sourceCodePointStart); sourceCodePoint < codePointCount; ++sourceCodePoint) {
            while(tokenIndex < tokenCount && timeline.tokenEndCodePoint[tokenIndex] <= sourceCodePoint) {
               ++tokenIndex;
            }

            if (tokenIndex >= tokenCount) {
               return Long.MAX_VALUE;
            }

            if (sourceCodePoint < timeline.tokenStartCodePoint[tokenIndex]) {
               continue;
            }

            int visibleOrdinal = timeline.resolveVisibleOrdinalInToken(sourceCodePoint);
            int visibleCount = Math.max(0, timeline.tokenVisibleCodePointCount[tokenIndex]);
            if (visibleOrdinal >= 0 && visibleCount > 0) {
               long tokenDurationMs = Math.max(1L, this.resolveTokenDurationMs(timeline, tokenIndex, tokenCount));
               double codePointDurationMs = (double)tokenDurationMs / (double)visibleCount;
               return (long)Math.floor((double)timeline.tokenTimeMs[tokenIndex] + codePointDurationMs * (double)visibleOrdinal);
            }
         }

         return Long.MAX_VALUE;
      }

      private int rebuildLanguageAwareGlyphRuns() {
         int codePointCount = this.visibleCharCount;
         this.glyphCodePointStart = this.ensureIntCapacity(this.glyphCodePointStart, Math.max(1, codePointCount));
         this.glyphCodePointCount = this.ensureIntCapacity(this.glyphCodePointCount, Math.max(1, codePointCount));
         int runCount = 0;
         int local = 0;

         while(local < codePointCount) {
            int runStart = local;
            int cp = this.rowCodePoints[local];
            if (this.isWordRunStartCodePoint(cp)) {
               ++local;

               while(local < codePointCount) {
                  int next = this.rowCodePoints[local];
                  if (this.isWordRunContinuationCodePoint(next)) {
                     ++local;
                  } else if (this.isWordJoinerCodePoint(next) && local + 1 < codePointCount && this.isWordRunContinuationCodePoint(this.rowCodePoints[local + 1])) {
                     ++local;
                  } else {
                     break;
                  }
               }

               while(local < codePointCount && this.isTrailingWordPunctuationCodePoint(this.rowCodePoints[local])) {
                  ++local;
               }

               while(local < codePointCount && this.isGlyphWhitespaceCodePoint(this.rowCodePoints[local])) {
                  ++local;
               }
            } else if (this.isGlyphWhitespaceCodePoint(cp)) {
               do {
                  ++local;
               } while(local < codePointCount && this.isGlyphWhitespaceCodePoint(this.rowCodePoints[local]));
            } else {
               ++local;
            }

            this.glyphCodePointStart[runCount] = runStart;
            this.glyphCodePointCount[runCount] = Math.max(1, local - runStart);
            ++runCount;
         }

         return runCount;
      }

      private boolean isWordRunStartCodePoint(int cp) {
         if (Character.isDigit(cp)) {
            return true;
         } else if (!Character.isLetter(cp)) {
            return false;
         } else {
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            return script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.GREEK || script == Character.UnicodeScript.CYRILLIC;
         }
      }

      private boolean isWordRunContinuationCodePoint(int cp) {
         int type = Character.getType(cp);
         return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK || type == Character.COMBINING_SPACING_MARK || this.isWordRunStartCodePoint(cp);
      }

      private boolean isWordJoinerCodePoint(int cp) {
         return cp == 39
               || cp == 8217
               || cp == 700
               || cp == 45
               || cp == 8208
               || cp == 8209
               || cp == 46
               || cp == 47
               || cp == 38;
      }

      private boolean isTrailingWordPunctuationCodePoint(int cp) {
         return cp == 33
               || cp == 34
               || cp == 37
               || cp == 41
               || cp == 44
               || cp == 46
               || cp == 58
               || cp == 59
               || cp == 63
               || cp == 93
               || cp == 125
               || cp == 161
               || cp == 191
               || cp == 8217
               || cp == 8221
               || cp == 8230
               || cp == 12289
               || cp == 12290
               || cp == 65281
               || cp == 65292
               || cp == 65306
               || cp == 65307
               || cp == 65311
               || cp == 65373
               || cp == 65341;
      }

      private boolean isGlyphWhitespaceCodePoint(int cp) {
         return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
      }

      private void applyGlyphRunsToViews(int runCount) {
         this.visibleGlyphCount = Math.max(0, runCount);
         this.ensureCharViewCapacity(this.visibleGlyphCount);
         this.markChildLayoutDirty();

         for(int i = 0; i < this.charViews.size(); ++i) {
            LyricGlyphRun charView = (LyricGlyphRun)this.charViews.get(i);
            if (i < this.visibleGlyphCount) {
               int start = Math.max(0, Math.min(this.visibleCharCount, this.glyphCodePointStart[i]));
               int count = Math.max(0, Math.min(this.visibleCharCount - start, this.glyphCodePointCount[i]));
               charView.setTextContent(count > 0 ? new String(this.rowCodePoints, start, count) : "");
               charView.setPresentationBlurRadiusPx(0.0F);
               charView.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
               if (this.usingGlyphViews && charView.getVisibility() != 0) {
                  charView.setVisibility(0);
               }
            } else if (charView.getVisibility() != 8) {
               charView.setVisibility(8);
            }
         }

         if (this.usingGlyphViews && this.getWidth() > 0 && this.getHeight() > 0) {
            this.measureGlyphChildren();
            this.layoutChildrenForPresentationScale();
            this.invalidate();
         }

         this.appliedGlyphSoftwareBlurRadiusPx = Float.NaN;
      }

      void setRowRainbow(@Nullable int[] palette, int startIndex, boolean perChar) {
         setRowRainbow(palette, startIndex, perChar, null);
      }

      void setRowRainbow(@Nullable int[] palette, int startIndex, boolean perChar, @Nullable int[] paletteIndices) {
         if (palette == null || palette.length == 0) {
            if (this.rowRainbowActive || this.rowRainbowPalette != null) {
               ++this.rowRainbowRevision;
            }
            this.rowRainbowPalette = null;
            this.rowRainbowPaletteIndices = null;
            this.rowRainbowActive = false;
            this.rowRainbowStart = 0;
            this.rowRainbowPerChar = true;
            return;
         }
         int nextStart = ((startIndex % palette.length) + palette.length) % palette.length;
         int[] nextIndices = perChar ? paletteIndices : null;
         if (this.rowRainbowActive && this.rowRainbowPalette == palette
               && this.rowRainbowStart == nextStart
               && this.rowRainbowPerChar == perChar
               && this.rowRainbowPaletteIndices == nextIndices) {
            return;
         }
         ++this.rowRainbowRevision;
         this.rowRainbowPalette = palette;
         this.rowRainbowPaletteIndices = nextIndices;
         this.rowRainbowActive = true;
         this.rowRainbowStart = nextStart;
         this.rowRainbowPerChar = perChar;
      }

      int getVisibleCodePointCount() {
         return this.visibleCodePointCount;
      }

      private int resolveRainbowColorAtOrdinal(int ordinal) {
         int[] palette = this.rowRainbowPalette;
         if (!this.rowRainbowActive || palette == null || palette.length == 0) {
            return this.currentSolidColor;
         }
         int length = palette.length;
         int[] paletteIndices = this.rowRainbowPaletteIndices;
         if (this.rowRainbowPerChar && paletteIndices != null && ordinal >= 0 && ordinal < paletteIndices.length) {
            int index = paletteIndices[ordinal] % length;
            if (index < 0) {
               index += length;
            }
            return palette[index];
         }
         return palette[((this.rowRainbowStart + Math.max(0, ordinal)) % length + length) % length];
      }

      private int resolveCodePointRainbowColor(int localCodePoint) {
         int ordinal = 0;
         if (this.rowRainbowPerChar && localCodePoint >= 0 && localCodePoint < this.codePointVisibleOrdinal.length) {
            ordinal = this.codePointVisibleOrdinal[localCodePoint];
         }
         return this.resolveRainbowColorAtOrdinal(ordinal);
      }

      private int resolveGlyphRainbowColor(int glyphIndex) {
         int[] palette = this.rowRainbowPalette;
         if (!this.rowRainbowActive || palette == null || palette.length == 0) {
            return this.currentSolidColor;
         }
         int codePointStart = glyphIndex >= 0 && glyphIndex < this.glyphCodePointStart.length ? this.glyphCodePointStart[glyphIndex] : 0;
         int rainbow = this.resolveCodePointRainbowColor(codePointStart);
         int alpha = this.currentSolidColor & 0xFF000000;
         return alpha != 0 ? (alpha | (rainbow & 0x00FFFFFF)) : rainbow;
      }

      void setRowVisualState(boolean active, int activeColor, int inactiveColor, long activeHdrColor, boolean useActiveHdrColor, float blurRadiusPx) {
         boolean keepKaraoke = active && this.karaokeMode && this.usingGlyphViews;
         int color = active ? activeColor : inactiveColor;
         if (!keepKaraoke && !this.karaokeMode && this.hasLastPlainVisualState
               && this.lastPlainVisualActive == active
               && this.lastPlainVisualColor == color
               && this.lastPlainVisualUseHdr == useActiveHdrColor
               && (!useActiveHdrColor || this.lastPlainVisualHdrColor == activeHdrColor)
               && Math.abs(this.lastPlainVisualBlurPx - blurRadiusPx) < 0.01F
               && this.lastPlainVisualRainbowRevision == this.rowRainbowRevision) {
            this.currentBlurRadiusPx = blurRadiusPx;
            return;
         }
         if (!keepKaraoke) {
            this.karaokeMode = false;
            this.lastKaraokeTimeline = null;
            this.lastKaraokeUseHdrHighlight = false;
         }
         this.currentSolidColor = color;
         this.hasLastPlainVisualState = true;
         this.lastPlainVisualActive = active;
         this.lastPlainVisualColor = color;
         this.lastPlainVisualUseHdr = useActiveHdrColor;
         this.lastPlainVisualHdrColor = activeHdrColor;
         this.lastPlainVisualBlurPx = blurRadiusPx;
         this.lastPlainVisualRainbowRevision = this.rowRainbowRevision;
         this.currentUseHdrColor = useActiveHdrColor;
         this.currentHdrColor = activeHdrColor;
         this.currentBlurRadiusPx = blurRadiusPx;
         if (!this.usingGlyphViews && this.visibleCharCount > 0) {
            this.ensureGlyphViewsForCurrentRow();
         }

         if (keepKaraoke) {
            this.syncUniformBlurState();
            return;
         }

         if (!this.usingGlyphViews) {
            this.syncUniformBlurState();
            this.applySolidVisualState();
         } else {
            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
               if (this.currentUseHdrColor) {
                  glyph.setTextColorLong(this.currentHdrColor);
               } else if (this.rowRainbowActive && this.rowRainbowPerChar && glyph.getLetterCount() > 1) {
                  // Finished, non-karaoke rows must keep the per-letter rainbow of a word run;
                  // colouring the whole run from its first character would flatten English and
                  // other multi-letter words after the line has left the karaoke window.
                  int runStart = i < this.glyphCodePointStart.length ? this.glyphCodePointStart[i] : i;
                  float finishScanX = glyph.getAdvanceWidthPx() + this.karaokeScanFeatherPx + 1.0F;
                  this.applyPerLetterRainbowColor(glyph, i, runStart, this.currentSolidColor,
                        this.currentSolidColor, finishScanX);
               } else {
                  glyph.setTextColorInt(this.resolveGlyphRainbowColor(i));
               }

               glyph.setPresentationBlurRadiusPx(0.0F);
               glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
            }

            this.syncUniformBlurState();
         }
      }

      void setRowHdrVisualState(boolean useHdrColor, long hdrColor) {
         if (this.karaokeMode) {
            return;
         }

         if (this.currentUseHdrColor == useHdrColor && this.currentHdrColor == hdrColor) {
            return;
         }

         this.currentUseHdrColor = useHdrColor;
         this.currentHdrColor = hdrColor;
         if (!this.usingGlyphViews) {
            this.applySolidVisualState();
            return;
         }

         for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
            LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
            if (this.currentUseHdrColor) {
               glyph.setTextColorLong(this.currentHdrColor);
            } else if (this.rowRainbowActive && this.rowRainbowPerChar && glyph.getLetterCount() > 1) {
               int runStart = i < this.glyphCodePointStart.length ? this.glyphCodePointStart[i] : i;
               float finishScanX = glyph.getAdvanceWidthPx() + this.karaokeScanFeatherPx + 1.0F;
               this.applyPerLetterRainbowColor(glyph, i, runStart, this.currentSolidColor,
                     this.currentSolidColor, finishScanX);
            } else {
               glyph.setTextColorInt(this.resolveGlyphRainbowColor(i));
            }
         }
      }

      private long resolveStableKaraokePositionMs(@NonNull KaraokeTimeline timeline, int lineCodePointStart, int lineCodePointCount, long positionMs, boolean allowBackstepStabilization) {
         boolean sameKaraokeLine = allowBackstepStabilization
               && this.karaokeMode
               && this.lastKaraokeTimeline == timeline
               && this.lastKaraokeLineStart == lineCodePointStart
               && this.lastKaraokeLineCount == lineCodePointCount
               && this.lastKaraokePositionMs != Long.MIN_VALUE;
         if (sameKaraokeLine && positionMs < this.lastKaraokePositionMs) {
            long backstepMs = this.lastKaraokePositionMs - positionMs;
            if (backstepMs <= KARAOKE_POSITION_BACKSTEP_TOLERANCE_MS) {
               return this.lastKaraokePositionMs;
            }
         }

         return positionMs;
      }

      private long resolveStableKaraokeLiftPositionMs(@NonNull KaraokeTimeline timeline, int lineCodePointStart, int lineCodePointCount, long positionMs, boolean allowBackstepStabilization) {
         boolean sameKaraokeLine = allowBackstepStabilization
               && this.karaokeMode
               && this.lastKaraokeTimeline == timeline
               && this.lastKaraokeLineStart == lineCodePointStart
               && this.lastKaraokeLineCount == lineCodePointCount
               && this.lastKaraokeLiftPositionMs != Long.MIN_VALUE;
         if (sameKaraokeLine && positionMs < this.lastKaraokeLiftPositionMs) {
            long backstepMs = this.lastKaraokeLiftPositionMs - positionMs;
            if (backstepMs <= KARAOKE_POSITION_BACKSTEP_TOLERANCE_MS) {
               return this.lastKaraokeLiftPositionMs;
            }
         }

         return positionMs;
      }

      void setKaraokeHighlight(@NonNull KaraokeTimeline timeline, int lineCodePointStart, int lineCodePointCount, long highlightPositionMs, long liftPositionMs, int revealedColor, int pendingColor, boolean useHdrHighlight, long revealedHdrColor, long pendingHdrColor, float blurRadiusPx, boolean allowBackstepStabilization) {
         if (this.prepDotsMode) {
            return;
         }

         int safeStart = Math.max(0, lineCodePointStart);
         int safeCount = Math.max(0, lineCodePointCount);
         long stablePositionMs = this.resolveStableKaraokePositionMs(timeline, safeStart, safeCount, highlightPositionMs, allowBackstepStabilization);
         long stableLiftPositionMs = this.resolveStableKaraokeLiftPositionMs(timeline, safeStart, safeCount, liftPositionMs, allowBackstepStabilization);
         boolean unchanged = this.karaokeMode
               && this.lastKaraokeTimeline == timeline
               && safeStart == this.lastKaraokeLineStart
               && safeCount == this.lastKaraokeLineCount
               && stablePositionMs == this.lastKaraokePositionMs
               && stableLiftPositionMs == this.lastKaraokeLiftPositionMs
               && revealedColor == this.lastKaraokeRevealColor
               && pendingColor == this.lastKaraokePendingColor
               && useHdrHighlight == this.lastKaraokeUseHdrHighlight
               && revealedHdrColor == this.lastKaraokeRevealHdrColor
               && pendingHdrColor == this.lastKaraokePendingHdrColor
               && Math.abs(blurRadiusPx - this.lastKaraokeBlurRadiusPx) < 0.01F;
         if (unchanged) {
            return;
         }

         this.karaokeMode = true;
         this.lastKaraokeTimeline = timeline;
         this.lastKaraokeLineStart = safeStart;
         this.lastKaraokeLineCount = safeCount;
         this.lastKaraokePositionMs = stablePositionMs;
         this.lastKaraokeLiftPositionMs = stableLiftPositionMs;
         this.lastKaraokeRevealColor = revealedColor;
         this.lastKaraokePendingColor = pendingColor;
         this.lastKaraokeUseHdrHighlight = useHdrHighlight;
         this.lastKaraokeRevealHdrColor = revealedHdrColor;
         this.lastKaraokePendingHdrColor = pendingHdrColor;
         this.lastKaraokeBlurRadiusPx = blurRadiusPx;
         this.currentBlurRadiusPx = Math.max(0.0F, blurRadiusPx);
         this.configureKaraokeGlyphRuns(timeline, safeStart, safeCount);
         this.ensureGlyphViewsForCurrentRow();

         int tokenCount = Math.min(timeline.tokenTimeMs.length, timeline.tokenEndCodePoint.length);
         int safeVisibleCount = Math.max(0, Math.min(this.visibleCharCount, safeCount));
         float rowScanXPx = this.resolveTimelineScanX(timeline, tokenCount, safeStart, safeVisibleCount, safeCount, this.codePointLeftPx, this.codePointAdvancePx, stablePositionMs);
         for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
            LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
            int runStart = i < this.glyphCodePointStart.length ? this.glyphCodePointStart[i] : i;
            int glyphRevealedColor = revealedColor;
            int glyphFinishedColor = revealedColor;
            int glyphPendingColor = pendingColor;
            if (this.rowRainbowActive && !useHdrHighlight) {
               int rainbow = this.resolveGlyphRainbowColor(i);
               int alphaMask = revealedColor & 0xFF000000;
               int opaqueRainbow = alphaMask | (rainbow & 0x00FFFFFF);
               if (this.rowRainbowPerChar) {
                  // Per-character: reached characters keep their own rainbow hue; the unscanned
                  // suffix stays the plain waiting colour passed in as pendingColor.
                  glyphRevealedColor = alphaMask | (rainbow & 0x00FFFFFF);
                  glyphFinishedColor = opaqueRainbow;
               } else {
                  // Line by line: reached characters share the line hue; the unscanned suffix
                  // also stays the plain waiting colour until the scan reaches it.
                  glyphRevealedColor = opaqueRainbow;
                  glyphFinishedColor = opaqueRainbow;
               }
            }
            if (runStart >= safeVisibleCount) {
               if (useHdrHighlight) {
                  glyph.setTextColorLong(revealedHdrColor);
               } else {
                  glyph.setTextColorInt(this.rowRainbowActive ? glyphPendingColor : glyphRevealedColor);
               }

               glyph.setTranslationY(0.0F);
               glyph.setPresentationTranslationYPx(0.0F);
               glyph.setPresentationBlurRadiusPx(0.0F);
               glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
            } else {
               float runLeftPx = runStart < this.codePointLeftPx.length ? this.codePointLeftPx[runStart] : 0.0F;
               float localScanX = rowScanXPx - runLeftPx;
               if (localScanX <= 0.0F) {
                  if (useHdrHighlight) {
                     glyph.setTextColorLong(pendingHdrColor);
                  } else {
                     glyph.setTextColorInt(glyphPendingColor);
                  }
               } else if (!useHdrHighlight && this.rowRainbowActive && this.rowRainbowPerChar && glyph.getLetterCount() > 1) {
                  // A word run spans several characters: colour each letter from its own codepoint
                  // ordinal. Once the whole word is behind the front, pin the scan there so the
                  // glyph state stops changing and no longer invalidates the row every frame.
                  float finishScanX = glyph.getAdvanceWidthPx() + this.karaokeScanFeatherPx + 1.0F;
                  float wordScanX = Math.min(localScanX, finishScanX);
                  this.applyPerLetterRainbowColor(glyph, i, runStart, revealedColor,
                        glyphPendingColor, wordScanX);
               } else if (localScanX >= glyph.getAdvanceWidthPx() + this.karaokeScanFeatherPx) {
                  if (useHdrHighlight) {
                     glyph.setTextColorLong(revealedHdrColor);
                  } else {
                     glyph.setTextColorInt(glyphFinishedColor);
                  }
               } else {
                  if (useHdrHighlight) {
                     glyph.setTextRevealScanWindowLong(pendingHdrColor, revealedHdrColor, localScanX, this.karaokeScanFeatherPx);
                  } else {
                     glyph.setTextRevealScanWindow(glyphPendingColor, glyphRevealedColor, localScanX, this.karaokeScanFeatherPx);
                  }
               }

               glyph.setTranslationY(0.0F);
               glyph.setPresentationTranslationYPx(this.resolveKaraokeGlyphLiftOffsetPx(i, stableLiftPositionMs));
               this.applyKaraokeLetterLifts(glyph, i, runStart, stableLiftPositionMs);
               glyph.setPresentationBlurRadiusPx(0.0F);
               glyph.setLongNoteGlow(
                     this.resolveKaraokeGlyphLongNoteGlowStrength(i, stableLiftPositionMs),
                     this.karaokeGlyphLongNoteGlowInnerRadiusPx,
                     this.karaokeGlyphLongNoteGlowOuterRadiusPx
               );
            }
         }

         this.syncUniformBlurState();
      }

      private void applyPerLetterRainbowColor(@NonNull LyricGlyphRun glyph,
                                              int glyphIndex,
                                              int runStart,
                                              int revealedColor,
                                              int pendingColor,
                                              float scanFrontPx) {
         int letterCount = glyph.getLetterCount();
         if (this.perLetterRainbowColorScratch.length < letterCount) {
            this.perLetterRainbowColorScratch = new int[letterCount];
            this.perLetterRainbowStartScratch = new float[letterCount];
            this.perLetterRainbowEndScratch = new float[letterCount];
         }
         float runLeftPx = runStart < this.codePointLeftPx.length ? this.codePointLeftPx[runStart] : 0.0F;
         int alphaMask = revealedColor & 0xFF000000;
         int lastCodePoint = Math.max(0, Math.min(this.visibleCharCount - 1, this.codePointLeftPx.length - 1));
         float runRightFallback = lastCodePoint < this.codePointLeftPx.length && lastCodePoint < this.codePointAdvancePx.length
               ? this.codePointLeftPx[lastCodePoint] + this.codePointAdvancePx[lastCodePoint]
               : runLeftPx;
         for (int letter = 0; letter < letterCount; letter++) {
            int letterCodePoint = runStart + glyph.getLetterCodePointIndex(letter);
            letterCodePoint = Math.max(0, Math.min(this.visibleCharCount - 1, letterCodePoint));
            int hue = this.resolveCodePointRainbowColor(letterCodePoint);
            this.perLetterRainbowColorScratch[letter] = alphaMask | (hue & 0x00FFFFFF);
            float left = letterCodePoint < this.codePointLeftPx.length
                  ? this.codePointLeftPx[letterCodePoint] - runLeftPx : 0.0F;
            int nextCodePoint = letter + 1 < letterCount
                  ? runStart + glyph.getLetterCodePointIndex(letter + 1)
                  : runStart + Math.max(1, glyphIndex < this.glyphCodePointCount.length ? this.glyphCodePointCount[glyphIndex] : 1);
            nextCodePoint = Math.max(letterCodePoint + 1, Math.min(this.visibleCharCount, nextCodePoint));
            float right = nextCodePoint < this.visibleCharCount && nextCodePoint < this.codePointLeftPx.length
                  ? this.codePointLeftPx[nextCodePoint] - runLeftPx
                  : runRightFallback - runLeftPx;
            if (right < left) {
               right = left + (letterCodePoint < this.codePointAdvancePx.length ? this.codePointAdvancePx[letterCodePoint] : 0.0F);
            }
            this.perLetterRainbowStartScratch[letter] = left;
            this.perLetterRainbowEndScratch[letter] = Math.max(left, right);
         }
         glyph.setPerLetterRainbow(this.perLetterRainbowColorScratch,
               this.perLetterRainbowStartScratch, this.perLetterRainbowEndScratch,
               letterCount, pendingColor, scanFrontPx, this.karaokeScanFeatherPx);
      }

      private float resolveKaraokeGlyphLiftOffsetPx(int glyphIndex, long positionMs) {
         return this.resolveKaraokeGlyphLiftOffsetPx(glyphIndex, 0L, positionMs, 0.0F);
      }

      /**
       * A word's letters rise one after another: each starts its own rise {@code delayMs} after
       * the word's, along the word's own curve. A held word (a long note) instead rises whole,
       * higher and with more rebound ({@link #KARAOKE_WORD_LONG_NOTE_LIFT_SCALE}), as far as the
       * row's frame leaves room for it with its glow.
       */
      private void applyKaraokeLetterLifts(@NonNull LyricGlyphRun glyph, int glyphIndex, int runStart, long positionMs) {
         int letters = glyph.getLetterCount();
         if (letters < 2 || glyphIndex < 0 || glyphIndex >= this.glyphLiftStartTimeMs.length) {
            // 这个字没有逐字抬升的资格：必须显式收掉上一次的抬升，否则它会带着旧高度留在屏幕上。
            glyph.clearLetterPresentationTranslationY();
            return;
         }

         long runStartMs = this.glyphLiftStartTimeMs[glyphIndex];
         if (runStartMs == Long.MAX_VALUE) {
            glyph.clearLetterPresentationTranslationY();
            return;
         }

         long nextStartGapMs = glyphIndex < this.glyphLiftNextStartGapMs.length ? this.glyphLiftNextStartGapMs[glyphIndex] : Long.MIN_VALUE;
         if (nextStartGapMs > KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS && this.karaokeGlyphLongNoteExtraLiftPx > 0.001F) {
            glyph.setPresentationTranslationYPx(this.resolveKaraokeGlyphLiftOffsetPx(glyphIndex, 0L, positionMs,
                  this.resolveWordLongNoteApexPx(nextStartGapMs)));
            return;
         }

         if (this.letterLiftScratchPx.length < letters) {
            this.letterLiftScratchPx = new float[letters];
         }

         long delayMs = 0L;
         for(int letter = 0; letter < letters; ++letter) {
            int codePoint = runStart + glyph.getLetterCodePointIndex(letter);
            long letterStartMs = codePoint >= 0 && codePoint < this.codePointLiftStartMs.length
                  ? this.codePointLiftStartMs[codePoint]
                  : Long.MAX_VALUE;
            // Untimed (a space, punctuation): it goes with the letter before it.
            if (letterStartMs != Long.MAX_VALUE) {
               delayMs = Math.max(0L, letterStartMs - runStartMs);
            }

            this.letterLiftScratchPx[letter] = this.resolveKaraokeGlyphLiftOffsetPx(glyphIndex, delayMs, positionMs, 0.0F);
         }

         glyph.setLetterPresentationTranslationYPx(this.letterLiftScratchPx, letters);
      }

      /** The long note's own peak height (how far above the line), as the word's curve gives it. */
      private float resolveLongNoteApexPx(long nextStartGapMs) {
         float durationRatio = Math.max(1.0F, (float)nextStartGapMs / (float)Math.max(1L, KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS));
         float liftMultiplier = Math.min(KARAOKE_GLYPH_LONG_NOTE_MAX_LIFT_MULTIPLIER, (float)Math.sqrt((double)durationRatio));
         return this.karaokeGlyphLongNoteExtraLiftPx * liftMultiplier;
      }

      /**
       * A held word's peak: 20 % above the usual one, though never so high that its glow's
       * visible spread (two sigma) passes the row's frame, which a blurred row draws inside of;
       * never below the usual peak either.
       */
      private float resolveWordLongNoteApexPx(long nextStartGapMs) {
         float usual = this.resolveLongNoteApexPx(nextStartGapMs);
         float scale = Math.max(0.0F, this.contentPresentationScale);
         float above = (float)this.getHeight() * 0.5F - this.charTextPx * 0.6F * scale;
         float glowSigma = 0.57735F * this.karaokeGlyphLongNoteGlowOuterRadiusPx * scale + 0.5F;
         float room = above - 2.0F * glowSigma - this.karaokeGlyphLongNoteBouncePx * KARAOKE_WORD_LONG_NOTE_LIFT_SCALE;
         return Math.max(usual, Math.min(usual * KARAOKE_WORD_LONG_NOTE_LIFT_SCALE, room));
      }

      /** {@code apexOverridePx} > 0: a held word's own peak (and a rebound grown in step). */
      private float resolveKaraokeGlyphLiftOffsetPx(int glyphIndex, long delayMs, long positionMs, float apexOverridePx) {
         if (glyphIndex < 0 || glyphIndex >= this.glyphLiftStartTimeMs.length || glyphIndex >= this.glyphLiftNaturalDurationMs.length) {
            return this.karaokeGlyphRestOffsetPx;
         }

         long runStartTimeMs = this.glyphLiftStartTimeMs[glyphIndex];
         if (runStartTimeMs == Long.MAX_VALUE) {
            return this.karaokeGlyphRestOffsetPx;
         }

         long startTimeMs = runStartTimeMs + Math.max(0L, delayMs);
         if (positionMs <= startTimeMs) {
            return this.karaokeGlyphRestOffsetPx;
         }

         long elapsedMs = Math.max(0L, positionMs - startTimeMs);
         long nextStartGapMs = glyphIndex < this.glyphLiftNextStartGapMs.length ? this.glyphLiftNextStartGapMs[glyphIndex] : Long.MIN_VALUE;
         boolean longNote = nextStartGapMs > KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS;
         if (!longNote || this.karaokeGlyphLongNoteExtraLiftPx <= 0.001F) {
            long durationMs = this.resolveKaraokeGlyphLiftDurationMs(glyphIndex);
            float progress = this.clamp01((float)elapsedMs / (float)Math.max(1L, durationMs));
            return this.lerp(this.karaokeGlyphRestOffsetPx, 0.0F, this.smootherStep(progress));
         }

         float usualApexPx = this.resolveLongNoteApexPx(nextStartGapMs);
         float apexOffsetPx = -(apexOverridePx > 0.0F ? apexOverridePx : usualApexPx);
         float bouncePx = this.karaokeGlyphLongNoteBouncePx
               * (apexOverridePx > 0.0F ? apexOverridePx / Math.max(0.001F, usualApexPx) : 1.0F);
         long riseSpanMs = Math.max(1L, nextStartGapMs - Math.max(0L, delayMs));
         if (elapsedMs <= riseSpanMs) {
            float riseProgress = this.smootherStep((float)elapsedMs / (float)riseSpanMs);
            return this.lerp(this.karaokeGlyphRestOffsetPx, apexOffsetPx, riseProgress);
         }

         long releaseElapsedMs = elapsedMs - riseSpanMs;
         if (releaseElapsedMs < KARAOKE_GLYPH_LONG_NOTE_FALL_MS) {
            float fallProgress = this.smootherStep((float)releaseElapsedMs / (float)Math.max(1L, KARAOKE_GLYPH_LONG_NOTE_FALL_MS));
            return this.lerp(apexOffsetPx, bouncePx, fallProgress);
         }

         long settleElapsedMs = releaseElapsedMs - KARAOKE_GLYPH_LONG_NOTE_FALL_MS;
         float settleProgress = this.smootherStep((float)settleElapsedMs / (float)Math.max(1L, KARAOKE_GLYPH_LONG_NOTE_SETTLE_MS));
         return this.lerp(bouncePx, 0.0F, settleProgress);
      }

      private float resolveKaraokeGlyphLongNoteGlowStrength(int glyphIndex, long positionMs) {
         if (glyphIndex < 0
               || glyphIndex >= this.glyphLiftStartTimeMs.length
               || glyphIndex >= this.glyphLiftNextStartGapMs.length
               || this.karaokeGlyphLongNoteGlowOuterRadiusPx <= 0.01F) {
            return 0.0F;
         }

         long startTimeMs = this.glyphLiftStartTimeMs[glyphIndex];
         long holdDurationMs = this.glyphLiftNextStartGapMs[glyphIndex];
         if (startTimeMs == Long.MAX_VALUE
               || holdDurationMs <= KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS
               || positionMs <= startTimeMs) {
            return 0.0F;
         }

         long elapsedMs = Math.max(0L, positionMs - startTimeMs);
         if (elapsedMs <= holdDurationMs) {
            long riseDurationMs = Math.min(
                  KARAOKE_GLYPH_LONG_NOTE_GLOW_RISE_MAX_MS,
                  Math.max(180L, Math.round((float)holdDurationMs * 0.22F))
            );
            float onset = this.smootherStep((float)elapsedMs / (float)Math.max(1L, riseDurationMs));
            float holdProgress = this.clamp01((float)elapsedMs / (float)Math.max(1L, holdDurationMs));
            float liftCoupling = this.lerp(0.76F, 0.94F, this.smootherStep(holdProgress));
            // One very shallow breath across the held note reads as organic light rather than
            // a looping pulse, and stays visually attached to the existing upward motion.
            float breath = 1.0F + 0.06F * (float)Math.sin(Math.PI * (double)holdProgress);
            return this.clamp01(onset * liftCoupling * breath);
         }

         long releaseElapsedMs = elapsedMs - holdDurationMs;
         long releaseDurationMs = KARAOKE_GLYPH_LONG_NOTE_FALL_MS + KARAOKE_GLYPH_LONG_NOTE_SETTLE_MS;
         float release = this.smootherStep((float)releaseElapsedMs / (float)Math.max(1L, releaseDurationMs));
         return this.clamp01(0.94F * (1.0F - release));
      }

      private long resolveKaraokeGlyphLiftDurationMs(int glyphIndex) {
         long naturalDurationMs = glyphIndex >= 0 && glyphIndex < this.glyphLiftNaturalDurationMs.length
               ? this.glyphLiftNaturalDurationMs[glyphIndex]
               : KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
         long averageDurationWithHeadroomMs = this.glyphRunKaraokeTimeline != null
               ? Math.max(1L, Math.round(
                     (float)this.glyphRunKaraokeTimeline.averageGlyphIntervalMs
                           * KARAOKE_GLYPH_AVERAGE_DURATION_HEADROOM_RATIO))
               : KARAOKE_GLYPH_LIFT_MIN_DURATION_MS;
         long lineAdaptiveMinimumMs = Math.max(
               KARAOKE_GLYPH_LIFT_MIN_DURATION_MS,
               averageDurationWithHeadroomMs);
         long durationMs = Math.max(lineAdaptiveMinimumMs, naturalDurationMs);
         if (glyphIndex >= 0 && glyphIndex < this.glyphLiftNextStartGapMs.length) {
            long nextStartGapMs = this.glyphLiftNextStartGapMs[glyphIndex];
            if (nextStartGapMs > KARAOKE_GLYPH_LONG_NOTE_THRESHOLD_MS) {
               durationMs = nextStartGapMs + KARAOKE_GLYPH_LONG_NOTE_FALL_MS + KARAOKE_GLYPH_LONG_NOTE_SETTLE_MS;
            }
         }

         return durationMs;
      }

      boolean hasInFlightKaraokeGlyphLift(long positionMs) {
         if (this.karaokeGlyphRestOffsetPx <= 0.001F) {
            return false;
         }

         int glyphCount = Math.min(this.visibleGlyphCount, Math.min(this.glyphLiftStartTimeMs.length, this.glyphLiftNaturalDurationMs.length));
         for(int glyphIndex = 0; glyphIndex < glyphCount; ++glyphIndex) {
            long startTimeMs = this.glyphLiftStartTimeMs[glyphIndex];
            if (startTimeMs == Long.MAX_VALUE || positionMs < startTimeMs) {
               continue;
            }

            long durationMs = this.resolveKaraokeGlyphLiftDurationMs(glyphIndex);
            long spreadMs = glyphIndex < this.glyphLiftLetterSpreadMs.length ? this.glyphLiftLetterSpreadMs[glyphIndex] : 0L;
            if (positionMs - startTimeMs < durationMs + spreadMs) {
               return true;
            }
         }

         return false;
      }

      void setRowBlurRadiusPx(float blurRadiusPx) {
         float safeBlurRadiusPx = Math.max(0.0F, blurRadiusPx);
         if (!(Math.abs(this.currentBlurRadiusPx - safeBlurRadiusPx) < 0.01F)) {
            this.currentBlurRadiusPx = safeBlurRadiusPx;
            if (!this.usingGlyphViews && this.visibleCharCount > 0) {
               this.ensureGlyphViewsForCurrentRow();
            }

            this.syncUniformBlurState();
         }
      }

      private void collapseGlyphViewsToSolidText() {
         if (!this.usingGlyphViews) {
            this.applySolidVisualState();
         } else {
            this.collapseGlyphViews();
            this.measureRowTextChild();
            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.layoutChildrenForPresentationScale();
               this.invalidate();
            } else {
               this.requestLayout();
            }

            this.syncUniformBlurState();
            this.applySolidVisualState();
         }
      }

      private float resolveTimelineScanX(@NonNull KaraokeTimeline timeline, int tokenCount, int rowCodePointStart, int visibleRowCodePointCount, int sourceRowCodePointCount, @NonNull float[] charLeftPx, @NonNull float[] charAdvancePx, long positionMs) {
         if (tokenCount <= 0 || visibleRowCodePointCount <= 0) {
            return -this.karaokeScanFeatherPx;
         } else {
            int tokenIndex = 0;

            for(int i = 0; i < tokenCount; ++i) {
               if (positionMs >= timeline.tokenTimeMs[i]) {
                  tokenIndex = i;
               } else {
                  break;
               }
            }

            int rowStart = rowCodePointStart;
            int rowEnd = rowStart + Math.max(0, sourceRowCodePointCount);
            int tokenStart = tokenIndex < timeline.tokenStartCodePoint.length ? timeline.tokenStartCodePoint[tokenIndex] : 0;
            int tokenEnd = tokenIndex < timeline.tokenEndCodePoint.length ? timeline.tokenEndCodePoint[tokenIndex] : rowEnd;
            if (tokenEnd <= rowStart) {
               return -this.karaokeScanFeatherPx;
            } else if (tokenStart >= rowEnd) {
               int lastVisibleIndex = Math.max(0, Math.min(visibleRowCodePointCount - 1, Math.min(charLeftPx.length, charAdvancePx.length) - 1));
               return charLeftPx[lastVisibleIndex] + charAdvancePx[lastVisibleIndex] + this.karaokeScanFeatherPx;
            }

            return this.resolveTokenScanX(timeline, tokenIndex, tokenCount, rowCodePointStart, visibleRowCodePointCount, sourceRowCodePointCount, charLeftPx, charAdvancePx, positionMs);
         }
      }

      private float resolveTokenScanX(@NonNull KaraokeTimeline timeline, int tokenIndex, int tokenCount, int rowCodePointStart, int visibleRowCodePointCount, int sourceRowCodePointCount, @NonNull float[] charLeftPx, @NonNull float[] charAdvancePx, long positionMs) {
         int visibleCount = tokenIndex < timeline.tokenVisibleCodePointCount.length ? timeline.tokenVisibleCodePointCount[tokenIndex] : 0;
         if (visibleCount <= 0 || visibleRowCodePointCount <= 0) {
            return 0.0F;
         } else {
            long tokenStartMs = timeline.tokenTimeMs[tokenIndex];
            float tokenDurationMs = (float)this.resolveTokenDurationMs(timeline, tokenIndex, tokenCount);
            float tokenLocal = this.clamp01((float)(positionMs - tokenStartMs) / Math.max(1.0F, tokenDurationMs));
            float visibleProgress = tokenLocal * (float)visibleCount;
            int targetOrdinal = Math.min(visibleCount - 1, Math.max(0, (int)Math.floor((double)visibleProgress)));
            float targetLocal = this.clamp01(visibleProgress - (float)targetOrdinal);
            int firstVisibleIndex = -1;
            int lastVisibleIndex = -1;
            int targetIndex = -1;
            int minOrdinal = Integer.MAX_VALUE;
            int maxOrdinal = Integer.MIN_VALUE;
            int tokenStart = tokenIndex < timeline.tokenStartCodePoint.length ? timeline.tokenStartCodePoint[tokenIndex] : 0;
            int tokenEnd = tokenIndex < timeline.tokenEndCodePoint.length ? timeline.tokenEndCodePoint[tokenIndex] : rowCodePointStart + sourceRowCodePointCount;

            for(int i = 0; i < visibleRowCodePointCount; ++i) {
               int globalCodePoint = rowCodePointStart + i;
               if (globalCodePoint >= tokenStart && globalCodePoint < tokenEnd) {
                  int ordinal = timeline.resolveVisibleOrdinalInToken(globalCodePoint);
                  if (ordinal >= 0) {
                     if (firstVisibleIndex < 0) {
                        firstVisibleIndex = i;
                     }

                     lastVisibleIndex = i;
                     minOrdinal = Math.min(minOrdinal, ordinal);
                     maxOrdinal = Math.max(maxOrdinal, ordinal);
                     if (ordinal == targetOrdinal) {
                        targetIndex = i;
                     }
                  }
               }
            }

            if (firstVisibleIndex >= 0 && lastVisibleIndex >= 0) {
               if (targetOrdinal < minOrdinal) {
                  return charLeftPx[firstVisibleIndex] - this.karaokeScanFeatherPx;
               } else if (targetOrdinal <= maxOrdinal && !(visibleProgress >= (float)maxOrdinal + 1.0F)) {
                  return targetIndex < 0 ? charLeftPx[firstVisibleIndex] - this.karaokeScanFeatherPx : charLeftPx[targetIndex] + charAdvancePx[targetIndex] * targetLocal;
               } else {
                  return charLeftPx[lastVisibleIndex] + charAdvancePx[lastVisibleIndex] + this.karaokeScanFeatherPx;
               }
            } else {
               return visibleProgress <= 0.0F ? -this.karaokeScanFeatherPx : charLeftPx[Math.max(0, Math.min(visibleRowCodePointCount - 1, charLeftPx.length - 1))] + this.karaokeScanFeatherPx;
            }
         }
      }

      private long resolveTokenDurationMs(@NonNull KaraokeTimeline timeline, int tokenIndex, int tokenCount) {
         long tokenStartMs = timeline.tokenTimeMs[tokenIndex];
         if (timeline.tokenEndTimeMs != null && tokenIndex < timeline.tokenEndTimeMs.length) {
            long explicitEndMs = timeline.tokenEndTimeMs[tokenIndex];
            if (explicitEndMs > tokenStartMs) {
               long durationMs = explicitEndMs - tokenStartMs;
               if (tokenIndex + 1 < tokenCount) {
                  long nextStartMs = timeline.tokenTimeMs[tokenIndex + 1];
                  if (nextStartMs > tokenStartMs) {
                     durationMs = Math.min(durationMs, nextStartMs - tokenStartMs);
                  }
               }
               // The last word keeps its own end time even when it rings past the next
               // line's start; terminalEndMs is only a fallback for untimed last words.
               return Math.max(1L, durationMs);
            }
         }

         if (tokenIndex + 1 < tokenCount) {
            long nextStartMs = timeline.tokenTimeMs[tokenIndex + 1];
            if (nextStartMs > tokenStartMs) {
               return nextStartMs - tokenStartMs;
            }
         } else if (timeline.terminalEndMs > tokenStartMs) {
            // Last word of the line: honour the held note instead of borrowing the previous word.
            return timeline.terminalEndMs - tokenStartMs;
         }

         if (tokenIndex > 0) {
            long previousStartMs = timeline.tokenTimeMs[tokenIndex - 1];
            if (tokenStartMs > previousStartMs) {
               return tokenStartMs - previousStartMs;
            }
         }

         return 180L;
      }

      void clearPrepDotsProgressState() {
         this.prepDotsProgressActive = false;
         this.lastPrepDotsFinalStageProgress = -1.0F;
         this.lastPrepDotsPhaseBase = 0.0F;
      }

      void applyPrepDotsProgress(float progress, float finalStageProgress, float phaseBase, boolean stabilizeVisualProgress) {
         if (this.prepDotsMode && this.visibleCharCount > 0) {
            this.ensureGlyphViewsForCurrentRow();
            if (!(progress < 0.0F) && !(progress >= 1.0F)) {
               float sequenceProgress = this.clamp01(phaseBase);
               float stableFinalStageProgress = finalStageProgress >= 0.0F ? this.clamp01(finalStageProgress) : -1.0F;
               if (stabilizeVisualProgress) {
                  if (this.prepDotsProgressActive) {
                     sequenceProgress = Math.max(this.lastPrepDotsPhaseBase, sequenceProgress);
                     if (stableFinalStageProgress >= 0.0F || this.lastPrepDotsFinalStageProgress >= 0.0F) {
                        stableFinalStageProgress = Math.max(Math.max(0.0F, this.lastPrepDotsFinalStageProgress), Math.max(0.0F, stableFinalStageProgress));
                     }
                  }

                  this.prepDotsProgressActive = true;
                  this.lastPrepDotsPhaseBase = sequenceProgress;
                  this.lastPrepDotsFinalStageProgress = stableFinalStageProgress;
               } else {
                  this.prepDotsProgressActive = true;
                  this.lastPrepDotsPhaseBase = sequenceProgress;
                  this.lastPrepDotsFinalStageProgress = stableFinalStageProgress;
               }

               float rowScale = 1.0F;
               float rowAlpha = 1.0F;
               float rowLift = 0.0F;
               float finalVanishProgress = 0.0F;
               float finalBoostedScale = 1.0F + INTRO_PREP_FINAL_SCALE_BOOST;
               if (stableFinalStageProgress >= 0.0F) {
                  float p = stableFinalStageProgress;
                  if (p < 0.62F) {
                     float t = this.easeOut(p / 0.62F);
                     rowScale = this.lerp(1.0F, finalBoostedScale, t);
                     rowLift = this.lerp(0.0F, -INTRO_PREP_FINAL_LIFT_PX, t);
                  } else {
                     float t = this.clamp01((p - 0.62F) / 0.38F);
                     float shrinkEase = t * t;
                     finalVanishProgress = shrinkEase;
                     rowScale = this.lerp(finalBoostedScale, INTRO_PREP_FINAL_VANISH_SCALE, shrinkEase);
                     rowAlpha = 1.0F - shrinkEase;
                     rowLift = this.lerp(-INTRO_PREP_FINAL_LIFT_PX, 0.0F, shrinkEase);
                  }
               }

               for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
                  LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
                  if (glyph.getVisibility() == 0) {
                     float lead = this.resolveDotLead(sequenceProgress, i);
                     float idleAlpha = INTRO_PREP_DOT_IDLE_ALPHA_BASE;
                     float activeAlpha = 0.88F;
                     float alpha = this.lerp(idleAlpha, activeAlpha, lead);
                     float dotScale = (INTRO_PREP_DOT_BASE_SCALE + lead * INTRO_PREP_DOT_ACTIVE_BOOST) * rowScale;
                     float blurRadiusPx = this.resolvePrepDotBlurRadiusPx(lead, rowScale, finalVanishProgress);
                     glyph.setAlpha(this.clamp01(alpha * rowAlpha));
                     glyph.setScaleX(dotScale);
                     glyph.setScaleY(dotScale);
                     glyph.setPresentationTranslationYPx(0.0F);
                     glyph.setTranslationY(rowLift);
                     glyph.setPresentationBlurRadiusPx(blurRadiusPx);
                     glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
                  }
               }
            } else {
               this.clearPrepDotsProgressState();
               this.hidePrepGlyphTransforms(finalStageProgress >= 1.0F ? INTRO_PREP_FINAL_VANISH_SCALE : INTRO_PREP_DOT_BASE_SCALE);
            }
         } else {
            this.clearPrepDotsProgressState();
            this.resetGlyphTransforms();
         }
      }

      private void resetGlyphTransforms() {
         for(int i = 0; i < this.charViews.size(); ++i) {
            LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
            glyph.setAlpha(1.0F);
            glyph.setScaleX(1.0F);
            glyph.setScaleY(1.0F);
            glyph.setTranslationY(0.0F);
            glyph.setPresentationTranslationYPx(0.0F);
            glyph.setPresentationBlurRadiusPx(0.0F);
            glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
         }

      }

      private void hidePrepGlyphTransforms(float hiddenScale) {
         float scale = Math.max(0.0F, hiddenScale);
         for(int i = 0; i < this.charViews.size(); ++i) {
            LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
            glyph.setAlpha(0.0F);
            glyph.setScaleX(scale);
            glyph.setScaleY(scale);
            glyph.setTranslationY(0.0F);
            glyph.setPresentationTranslationYPx(0.0F);
            glyph.setPresentationBlurRadiusPx(0.0F);
            glyph.setLongNoteGlow(0.0F, this.karaokeGlyphLongNoteGlowInnerRadiusPx, this.karaokeGlyphLongNoteGlowOuterRadiusPx);
         }

      }

      protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
         int width = MeasureSpec.getSize(widthMeasureSpec);
         int height = MeasureSpec.getSize(heightMeasureSpec);
         int childW = MeasureSpec.makeMeasureSpec(0, 0);
         int childH = MeasureSpec.makeMeasureSpec(0, 0);
         if (this.usingGlyphViews) {
            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
               if (child.getVisibility() == 0) {
                  child.measure(childW, childH);
               }
            }
         } else {
            this.rowTextView.measure(childW, childH);
         }

         // Glyph sizes may have changed; the next layout must place them again even when this
         // row keeps its frame.
         this.markChildLayoutDirty();
         this.setMeasuredDimension(width, height);
      }

      protected void onLayout(boolean changed, int l, int t, int r, int b) {
         int width = this.getWidth();
         int height = this.getHeight();
         if (width > 0 && height > 0) {
            this.layoutChildrenForPresentationScale();
         }
      }

      private void layoutChildrenForPresentationScale() {
         int width = this.getWidth();
         int height = this.getHeight();
         if (width > 0 && height > 0) {
            if (!this.shouldLayoutChildren(width, height)) {
               return;
            }

            this.childLayoutDirty = false;
            this.lastChildLayoutWidth = width;
            this.lastChildLayoutHeight = height;
            this.lastChildLayoutGlyphMode = this.usingGlyphViews;
            this.lastChildLayoutScale = this.contentPresentationScale;
            this.lastChildLayoutPressedProgress = this.pressedFeedbackProgress;
            this.lastChildLayoutOverflowPx = this.blurBoundsOverflowPx;
            int pressedOffsetY = Math.round(this.pressedContentSinkPx * this.pressedFeedbackProgress);
            float contentLeft = this.blurBoundsOverflowPx;
            float contentRight = Math.max(contentLeft + 1.0F, (float)width - this.blurBoundsOverflowPx);
            if (!this.usingGlyphViews) {
               int childW = this.rowTextView.getMeasuredWidth();
               int childH = this.rowTextView.getMeasuredHeight();
               int scaledChildW = Math.max(1, Math.round((float)childW * this.contentPresentationScale));
               int scaledChildH = Math.max(1, Math.round((float)childH * this.contentPresentationScale));
               int childTop = (height - scaledChildH) / 2 + pressedOffsetY;
               int childLeft = Math.round(contentLeft - this.rowTextView.getEdgePaddingPx() * this.contentPresentationScale);
               this.rowTextView.layout(childLeft, childTop, childLeft + scaledChildW, childTop + scaledChildH);
            } else {
               this.laidOutGlyphCount = 0;
               for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
                  LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
                  this.laidOutGlyphCount = i + 1;
                  if (child.getVisibility() == 0) {
                     int childW = child.getMeasuredWidth();
                     int childH = child.getMeasuredHeight();
                     int scaledChildW = Math.max(1, Math.round((float)childW * this.contentPresentationScale));
                     int scaledChildH = Math.max(1, Math.round((float)childH * this.contentPresentationScale));
                     int childTop = (height - scaledChildH) / 2 + pressedOffsetY;
                     float glyphLeft = contentLeft + this.resolveGlyphRunLeftPx(i) * this.contentPresentationScale;
                     int childLeft = Math.round(glyphLeft - child.getEdgePaddingPx() * this.contentPresentationScale);
                     child.layout(childLeft, childTop, childLeft + scaledChildW, childTop + scaledChildH);
                     if (glyphLeft + child.getAdvanceWidthPx() * this.contentPresentationScale >= contentRight + child.getEdgePaddingPx() * this.contentPresentationScale) {
                        break;
                     }
                  }
               }

            }
         }
      }

      private boolean shouldLayoutChildren(int width, int height) {
         return this.childLayoutDirty
               || this.lastChildLayoutWidth != width
               || this.lastChildLayoutHeight != height
               || this.lastChildLayoutGlyphMode != this.usingGlyphViews
               || Math.abs(this.lastChildLayoutScale - this.contentPresentationScale) > 0.001F
               || Math.abs(this.lastChildLayoutPressedProgress - this.pressedFeedbackProgress) > 0.001F
               || Math.abs(this.lastChildLayoutOverflowPx - this.blurBoundsOverflowPx) > 0.01F;
      }

      private void markChildLayoutDirty() {
         this.childLayoutDirty = true;
      }

      private void ensureGlyphViewsForCurrentRow() {
         if (!this.usingGlyphViews) {
            this.primeGlyphViewsIfNeeded();
            int required = this.visibleGlyphCount;

            for(int i = 0; i < this.charViews.size(); ++i) {
               LyricGlyphRun charView = (LyricGlyphRun)this.charViews.get(i);
               if (i < required) {
                  if (charView.getVisibility() != 0) {
                     charView.setVisibility(0);
                  }

                  if (this.currentUseHdrColor) {
                     charView.setTextColorLong(this.currentHdrColor);
                  } else {
                     charView.setTextColorInt(this.resolveGlyphRainbowColor(i));
                  }
               } else if (charView.getVisibility() != 8) {
                  charView.setVisibility(8);
               }
            }

            this.rowTextView.setVisibility(8);
            this.usingGlyphViews = true;
            this.appliedGlyphSoftwareBlurRadiusPx = Float.NaN;
            this.markChildLayoutDirty();
            if (this.getWidth() > 0 && this.getHeight() > 0) {
               this.measureGlyphChildren();
               this.layoutChildrenForPresentationScale();
               this.invalidate();
            } else {
               this.requestLayout();
            }

            this.syncUniformBlurState();
         }
      }

      private void collapseGlyphViews() {
         if (!this.usingGlyphViews && this.rowTextView.getVisibility() != 0) {
            this.rowTextView.setVisibility(0);
         }

         this.usingGlyphViews = false;
         this.rowTextView.setVisibility(0);
         this.appliedGlyphSoftwareBlurRadiusPx = Float.NaN;
         this.applyRowRenderEffectBlur(0.0F);
         this.markChildLayoutDirty();

         for(int i = 0; i < this.charViews.size(); ++i) {
            LyricGlyphRun charView = (LyricGlyphRun)this.charViews.get(i);
            if (charView.getVisibility() != 8) {
               charView.setVisibility(8);
            }
         }
      }

      private void measureRowTextChild() {
         int childW = MeasureSpec.makeMeasureSpec(0, 0);
         int childH = MeasureSpec.makeMeasureSpec(0, 0);
         this.rowTextView.measure(childW, childH);
      }

      private void measureGlyphChildren() {
         int childW = MeasureSpec.makeMeasureSpec(0, 0);
         int childH = MeasureSpec.makeMeasureSpec(0, 0);

         for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
            LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
            if (child.getVisibility() == 0) {
               child.measure(childW, childH);
            }
         }

      }

      private void layoutGlyphChildren() {
         int width = this.getWidth();
         int height = this.getHeight();
         if (width > 0 && height > 0) {
            float contentLeft = this.blurBoundsOverflowPx;
            float contentRight = Math.max(contentLeft + 1.0F, (float)width - this.blurBoundsOverflowPx);

            this.laidOutGlyphCount = 0;
            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun child = (LyricGlyphRun)this.charViews.get(i);
               this.laidOutGlyphCount = i + 1;
               if (child.getVisibility() == 0) {
                  int childW = child.getMeasuredWidth();
                  int childH = child.getMeasuredHeight();
                  int childTop = (height - childH) / 2;
                  float glyphLeft = contentLeft + this.resolveGlyphRunLeftPx(i);
                  int childLeft = Math.round(glyphLeft - child.getEdgePaddingPx());
                  child.layout(childLeft, childTop, childLeft + childW, childTop + childH);
                  if (glyphLeft + child.getAdvanceWidthPx() >= contentRight + child.getEdgePaddingPx()) {
                     break;
                  }
               }
            }

         }
      }

      private float resolveGlyphRunLeftPx(int glyphIndex) {
         if (glyphIndex < 0 || glyphIndex >= this.glyphCodePointStart.length) {
            return 0.0F;
         }

         int codePointIndex = Math.max(0, Math.min(this.visibleCharCount - 1, this.glyphCodePointStart[glyphIndex]));
         return codePointIndex >= 0 && codePointIndex < this.codePointLeftPx.length ? this.codePointLeftPx[codePointIndex] : 0.0F;
      }

      private void applySolidVisualState() {
         // 整行绘制时按这句第一个字定色相，彩虹歌词至少逐句不同色。
         if (this.currentUseHdrColor) {
            this.rowTextView.setTextColorLong(this.currentHdrColor);
         } else {
            this.rowTextView.setTextColorInt(this.currentSolidColor);
         }

         this.rowTextView.setBlurRadiusPx(this.currentBlurRadiusPx);
         this.rowTextView.setPresentationBlurRadiusPx(0.0F);
      }

      private void syncUniformBlurState() {
         if (!this.usingGlyphViews) {
            this.applyRowRenderEffectBlur(0.0F);
            this.appliedGlyphSoftwareBlurRadiusPx = Float.NaN;
            this.rowTextView.setBlurRadiusPx(this.currentBlurRadiusPx);
            this.rowTextView.setPresentationBlurRadiusPx(0.0F);
         } else {
            // 预排三点那一行用不了整行 RenderEffect（会盖掉三点），只能退回逐字 BlurMaskFilter：
            // 一行两百个字形各做一次软件模糊，低端机在这里掉帧。预排行本来就在远处、本来就暗，
            // 直接不模糊——既省掉每帧几十毫秒的软件模糊，也看不出差别。
            float blurRadiusPx = this.prepDotsMode ? 0.0F : this.currentBlurRadiusPx;
            boolean useRowRenderEffectBlur = this.shouldUseRowRenderEffectBlur();
            this.applyUniformGlyphSoftwareBlurRadius(useRowRenderEffectBlur ? 0.0F : blurRadiusPx);
            this.applyRowRenderEffectBlur(useRowRenderEffectBlur ? blurRadiusPx : 0.0F);
         }
      }

      private boolean shouldUseRowRenderEffectBlur() {
         return VERSION.SDK_INT >= 31 && this.usingGlyphViews && !this.prepDotsMode && this.visibleGlyphCount > 0 && this.currentBlurRadiusPx > 0.01F;
      }

      private void applyUniformGlyphSoftwareBlurRadius(float blurRadiusPx) {
         if (!(Math.abs(this.appliedGlyphSoftwareBlurRadiusPx - blurRadiusPx) < 0.01F)) {
            this.appliedGlyphSoftwareBlurRadiusPx = blurRadiusPx;

            for(int i = 0; i < this.visibleGlyphCount && i < this.charViews.size(); ++i) {
               LyricGlyphRun glyph = (LyricGlyphRun)this.charViews.get(i);
               if (glyph.getVisibility() == 0) {
                  glyph.setBlurRadiusPx(blurRadiusPx);
               }
            }

         }
      }

      /**
       * A blurred row is a layer holding its blurred content. As a View RenderEffect the blur ran
       * again (on Skia GL) every time the row was drawn, and the lyrics are redrawn for every MV
       * frame and every frame of a karaoke line or a drag: a blur per row per frame. In the layer
       * it runs only when the row itself changes (its text, colour or radius).
       */
      private void applyRowRenderEffectBlur(float blurRadiusPx) {
         if (VERSION.SDK_INT >= 31) {
            if (!(Math.abs(this.appliedRowRenderBlurRadiusPx - blurRadiusPx) < 0.01F)) {
               this.appliedRowRenderBlurRadiusPx = blurRadiusPx;
               this.rowBlurEffect = resolveCachedRowBlurRenderEffect(blurRadiusPx);
               int layerType = this.rowBlurEffect != null ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
               if (this.getLayerType() != layerType) {
                  this.setLayerType(layerType, null);
               }
               this.invalidate();
            }
         }
      }

      @Nullable
      private static RenderEffect resolveCachedRowBlurRenderEffect(float blurRadiusPx) {
         if (VERSION.SDK_INT >= 31 && !(blurRadiusPx <= 0.01F)) {
            int key = Math.round(blurRadiusPx * 100.0F);
            synchronized(ROW_BLUR_EFFECT_CACHE_LOCK) {
               RenderEffect cached = (RenderEffect)ROW_BLUR_EFFECT_CACHE.get(key);
               if (cached != null) {
                  return cached;
               } else {
                  RenderEffect created = RenderEffect.createBlurEffect((float)key / 100.0F, (float)key / 100.0F, TileMode.CLAMP);
                  ROW_BLUR_EFFECT_CACHE.put(key, created);
                  return created;
               }
            }
         } else {
            return null;
         }
      }

      private void ensureCharViewCapacity(int count) {
         while(this.charViews.size() < count) {
            LyricGlyphRun glyph = new LyricGlyphRun(this, this.glyphPaints);
            glyph.setTextSizePx(this.charTextPx);
            glyph.setWeightStrengthPx(this.weightStrengthPx);
            glyph.setEdgePaddingPx(this.glyphEdgePaddingPx);
            glyph.setPresentationTextScale(this.contentPresentationScale);
            glyph.setVisibility(8);
            this.charViews.add(glyph);
         }

         this.applyGlyphWeightMode();
      }

      private void applyGlyphWeightMode() {
         float weight = this.prepDotsMode ? this.prepDotWeightStrengthPx : this.weightStrengthPx;

         for(int i = 0; i < this.charViews.size(); ++i) {
            ((LyricGlyphRun)this.charViews.get(i)).setWeightStrengthPx(weight);
         }

      }

      private float resolveDotLead(float revealPhase, int dotIndex) {
         if (dotIndex < 0) {
            return 0.0F;
         } else {
            int clampedIndex = Math.min(2, dotIndex);
            float segment = 0.33333334F;
            float start = (float)clampedIndex * segment;
            float end = start + segment;
            if (revealPhase <= start) {
               return 0.0F;
            } else if (revealPhase >= end) {
               return 1.0F;
            } else {
               float local = (revealPhase - start) / segment;
               return this.easeOut(local);
            }
         }
      }

      private float resolvePrepDotBlurRadiusPx(float lead, float rowScale, float finalVanishProgress) {
         float dotScaleProgress = this.clamp01(lead);
         float finalScaleProgress = 0.0F;
         if (rowScale > 1.0F) {
            finalScaleProgress = this.clamp01((rowScale - 1.0F) / 0.17F);
         }

         float blurDismissProgress = Math.max(dotScaleProgress, finalScaleProgress);
         float vanishBlurProgress = this.clamp01(finalVanishProgress);
         float rawBlurRadiusPx = this.prepDotRestBlurPx * ((1.0F - blurDismissProgress) + vanishBlurProgress * 0.85F);
         if (rawBlurRadiusPx <= 0.01F) {
            return 0.0F;
            } else {
               float quantum = Math.max(0.01F, this.blurRadiusQuantizePx);
               return (float)Math.round(rawBlurRadiusPx / quantum) * quantum;
            }
         }

      @NonNull
      private float[] ensureFloatCapacity(@NonNull float[] values, int requiredSize) {
         if (values.length >= requiredSize) {
            return values;
         } else {
            int capacity = Math.max(requiredSize, Math.max(8, values.length * 2));
            return new float[capacity];
         }
      }

      @NonNull
      private int[] ensureIntCapacity(@NonNull int[] values, int requiredSize) {
         if (values.length >= requiredSize) {
            return values;
         } else {
            int capacity = Math.max(requiredSize, Math.max(8, values.length * 2));
            return new int[capacity];
         }
      }

      @NonNull
      private long[] ensureLongCapacity(@NonNull long[] values, int requiredSize) {
         if (values.length >= requiredSize) {
            return values;
         } else {
            int capacity = Math.max(requiredSize, Math.max(8, values.length * 2));
            return new long[capacity];
         }
      }

      private float clamp01(float value) {
         if (value < 0.0F) {
            return 0.0F;
         } else {
            return value > 1.0F ? 1.0F : value;
         }
      }

      private float easeOut(float value) {
         float t = this.clamp01(value);
         float inv = 1.0F - t;
         return 1.0F - inv * inv * inv;
      }

      private float smootherStep(float value) {
         float t = this.clamp01(value);
         return t * t * t * (t * (t * 6.0F - 15.0F) + 10.0F);
      }

      private float lerp(float start, float end, float value) {
         return start + (end - start) * this.clamp01(value);
      }
   }

   public interface OnLyricSeekListener {
      void onLyricSeekRequested(long var1);
   }


   public interface OnRowsReadyListener {
      void onRowsReady();
   }

   public interface OnTranslationStateChangeListener {
      void onTranslationStateChanged(boolean var1, boolean var2);
   }
}
