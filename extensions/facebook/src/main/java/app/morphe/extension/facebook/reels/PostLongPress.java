/*
 * Copyright 2026 Hushfacebook contributors
 * https://github.com/SysAdminDoc/Hushfacebook
 */
package app.morphe.extension.facebook.reels;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.Window;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.morphe.extension.facebook.media.PinchZoom;
import app.morphe.extension.facebook.settings.FamilyNames;
import app.morphe.extension.facebook.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.diagnostics.HookStatus;

/**
 * Long press opens comments, on a feed post (issue #179). Reels have a long-press handler to hook
 * (see {@link ReelGestures}); a feed post has none, so this one times the press itself.
 *
 * <p>Every touch on a Facebook screen comes here first, from FbFragmentActivity's dispatchTouchEvent.
 * With the switch on, a finger that goes down starts a timer of the system's long-press length, and
 * moving past the touch slop, a second finger, a lift or a cancel stops it. When it runs out, the
 * press must sit in a feed post: a row of a list that scrolls up and down, not a full-size page like
 * a reel's, with no carousel, pager or video's bar in the way. Litho draws a post's parts as plain hosts, and a
 * host lists the text it draws (ComponentHost.getTextContent, which 583 keeps by name), so a long
 * press of its own on the way that draws text, or holds a host that does, is the post text, which
 * copies itself, and stays Facebook's. Anything else is judged by how wide it's drawn. The S22's
 * feed photo spans the row edge to edge and its long press shows nothing, so it counts as the
 * photo, and its pending long press is cancelled before the click. A shared post's photo sits
 * inside the shared box's side margins, as the text does (the text's host hangs past them, so
 * only the clipped width shows), so a Litho host that draws no text counts as the photo when it
 * shows across nine tenths of the row; a host whose text can't be read keeps the edge-to-edge
 * rule. A profile picture, Like or grid tile is narrower still: those, and a long press inside
 * another, stay Facebook's. On 586 the profile picture and the menu button take only a tap, so
 * any view taking a tap and no long press under a fifth of the row wide stays Facebook's too.
 *
 * <p>The row's Comment button is found by the footer's order, since its label is translated and
 * 583 has no resource names: the lowest line of three or more clickable views sharing one top and
 * bottom, the first three touching, in reading order (right to left in RTL). Like comes first and
 * Comment second. The innermost clickable views count, since the S22 draws the footer as one
 * clickable bar holding its buttons, and nested lists and scrollers aren't searched, so a People
 * You May Know carousel's Add friend buttons are never candidates. Litho mounts only what's on
 * screen, so a post running past the bottom of the feed has no footer yet: the feed is scrolled up
 * by what's under and the footer looked for again over the next frames. The button is clicked, and
 * the rest of the gesture goes to Facebook as a cancel so the lift doesn't also open the photo it
 * landed on. A post without that footer line is left to Facebook. The button opens the sheet to
 * write, focusing the comment box with the keyboard up; a hold opens it to read, so the first sheet
 * made right after the click keeps the keyboard down ({@link #keyboardOnFirstLoad}).
 *
 * <p>A post whose author turned comments off has no Comment button, so its second footer button is
 * whatever follows Like there (Share or Send), which opens its own sheet and posts nothing. With the
 * switch off, with Hushfacebook paused or when anything in here fails, touches go through untouched.
 * A press on a Pinch to zoom copy that stays up is the zoom's, so it starts no timer. A hold on a
 * feed video is Hold a feed video for 2x's while that switch is on ({@link FeedVideoHold#takes}).
 *
 * <p>The same timer serves Select part of a post's text (#294): every hold that reaches the time
 * arms {@link PostTextSelect}, which opens the text Facebook's own long press copies. With only
 * that switch on, the hold itself is always left to Facebook.
 *
 * <p>The same hold serves Hold a feed photo to react and Hold a feed video to react (#454): with the
 * switch for what the finger is on, a feed video or anything else above the footer, the post's
 * Like, the first button of the footer line, gets the long press instead of Comment getting a click
 * ({@link ReactionHold}), and it wins over Long press opens comments on a feed post. With that
 * switch off the hold opens comments, or with Long press opens comments off too stays Facebook's.
 *
 * <p>A held press left to Facebook counts why, and with Debug logging on logs the view under the
 * finger, so a phone's report says which check passed the hold over.
 */
public final class PostLongPress {
    private static final String FAMILY = FamilyNames.REEL_GESTURES;

    /** Counted for each press held on a feed post. */
    static final String HELD = "feed post held";
    /** Counted for each feed post whose comments a held press opened. */
    static final String OPENED = "feed post comments opened";
    /** Counted for each held post with no footer line to find the Comment button in. */
    static final String NO_BUTTON = "no Comment button in the row";
    /** Counted for each held post scrolled up to bring its unmounted footer on screen. */
    static final String SCROLLED = "feed post scrolled to its footer";
    /** Counted for each comment sheet a held press opened whose keyboard was kept down. */
    static final String KEYBOARD_DOWN = "feed post comments opened without the keyboard";
    /** Counted for each press held to the long-press time, before anything about it is checked. */
    static final String TIMED = "feed press held to the time";
    /** Counted for a press lifted after the long-press time whose timer hadn't run yet. */
    static final String LIFTED_LATE = "feed press lifted before its timer ran";
    // Why a held press was left to Facebook.
    static final String LOST_FOCUS = "feed hold passed: window not focused";
    static final String OWN_LONG_PRESS = "feed hold passed: its own long press, inside another";
    static final String NO_LIST = "feed hold passed: in no feed list";
    static final String STILL_LIST = "feed hold passed: list doesn't scroll up and down";
    static final String FULL_PAGE = "feed hold passed: full-size page";
    static final String NARROW_LONG_PRESS = "feed hold passed: its own long press, narrower than the row";
    static final String ON_TEXT = "feed hold passed: its own long press, on text";
    static final String SCROLLER = "feed hold passed: in a scroller or pager";
    static final String ON_FOOTER = "feed hold passed: on or under the footer";
    static final String ON_BUTTON = "feed hold passed: its own tap, on a small button";
    static final String ON_VIDEO = "feed hold passed: on a feed video the hold speeds up";
    static final String ON_BAR = "feed hold passed: on a video's bar";
    static final String REACT_OFF = "feed hold passed: its photo or video react switch is off";

    /** The kept name of the list every feed is drawn in; Facebook's own lists extend it. */
    static final String LIST = "androidx.recyclerview.widget.RecyclerView";
    private static final String PAGER = "androidx.viewpager.widget.ViewPager";

    /** How far apart, in pixels, two footer buttons may sit and still count as touching. */
    private static final int TOUCHING = 2;
    /** How many times a small button fits across the row: a profile picture or a menu button does. */
    private static final int BUTTON = 5;
    /** The fewest buttons a footer line has: Like, Comment and Share. */
    private static final int FOOTER = 3;
    /** How many more times, and how many milliseconds apart, a scrolled post's footer is looked for. */
    private static final int SHOW_TRIES = 3;
    private static final long SHOW_WAIT = 50L;
    /** How long after a hold clicks Comment the sheet it opens may still be made, in milliseconds. */
    private static final long SHEET_WAIT = 2000L;

    /** How far a tapped view is climbed to find the footer line of the post it's in. */
    private static final int ABOVE_DEPTH = 16;

    /** Counted for each press on a reaction count whose lift liked the post instead of opening a sheet. */
    static final String COUNT_LIKED = "reaction count tap liked the post";
    /** Counted for each hold on the reaction count that opened Facebook's reactors list. */
    static final String COUNT_LIST = "reaction count hold opened the reactors list";
    /** The longest a count tap's own like and Facebook's answer to the same tap are taken as one. */
    private static final long COUNT_ONE_TAP = 1000L;

    private static Handler main;
    /** A press that started on the reaction count, so its lift likes the post instead of opening a sheet. */
    private static boolean countTap;
    /** The Like button this press's count tap goes to. */
    private static WeakReference<View> countLike = new WeakReference<>(null);
    /** The hold opened the reactors list from the reaction count, so the rest of its gesture is spent. */
    private static boolean countHeld;
    /** When, in uptime, a hold asked Facebook to open that list, so the count's redirect lets it through. */
    private static volatile long countListAt;
    /** When, in uptime, a count tap liked the post, so the hook on Facebook's own handler holds still. */
    private static volatile long countLikedAt;
    private static WeakReference<View> pressedRoot = new WeakReference<>(null);
    private static WeakReference<View> lastRoot = new WeakReference<>(null);
    private static float downX;
    private static float downY;
    private static int slop;
    /** When, in uptime, the press being timed went down. */
    private static long downAt;
    /** How much sooner than this press's timer, in milliseconds, Facebook's own long press may run. */
    static final long HELD_SLACK = 100L;
    private static boolean timing;
    /** The timeout used for the press currently being timed, in milliseconds. */
    private static long activeTimeout;
    /** The press opened comments, so every later event of the gesture becomes a cancel. */
    private static boolean swallowing;
    /** The held press reacts, its photo's or video's Hold to react switch being on, instead of opening comments. */
    private static boolean reacting;
    /** Counts finger-downs, so a footer looked for after a scroll is only clicked for the same press. */
    private static int presses;
    /** Until when, in uptime, the next comment sheet made comes from a hold's click; 0 when none is due. */
    private static volatile long sheetDue;
    /** Why the last {@link #rowAt} found no row, one of the passed labels above. */
    @Nullable static String passedOver;
    private static final Runnable FIRE = PostLongPress::fire;

    private PostLongPress() {
    }

    /** Injection point, first thing in FbFragmentActivity.dispatchTouchEvent. */
    public static void touch(@Nullable Activity activity, @Nullable MotionEvent event) {
        try {
            if (activity == null || event == null) return;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) PostTextSelect.pressedOn(activity);
            Window window = activity.getWindow();
            touch(window == null ? null : window.getDecorView(), event);
        } catch (Throwable failure) {
            stop();
            swallowing = false;
            HookStatus.threw(FAMILY, "feed long press", failure);
        }
    }

    /** One touch on the window whose top view is [root]. */
    static void touch(@Nullable View root, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            presses++;
            swallowing = false;
            ReactionHold.pressed();
            stop();
            if (root == null || !Utils.settingsReady()) return;
            boolean select = Settings.SELECT_POST_TEXT.get();
            boolean directLike = Settings.DIRECT_LIKE_ON_CLICK.get();
            if (!select && !Settings.LONG_PRESS_OPENS_COMMENTS.get() && !ReactionHold.on() && !directLike) return;
            if (PinchZoom.covers(root)) return;
            HookStatus.invoked(FAMILY);
            if (select) PostTextSelect.listen(root.getContext());
            pressedRoot = new WeakReference<>(root);
            lastRoot = new WeakReference<>(root);
            downX = event.getRawX();
            downY = event.getRawY();
            downAt = event.getDownTime();
            slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
            timing = true;
            // A press on the reaction count ("923 reactions", right after the Like button) likes the post
            // on its lift instead: Facebook answers that press by opening a sheet of its own.
            countLikedAt = 0L;
            countTap = false;
            countHeld = false;
            if (directLike) {
                List<View> footer = footerAbove(hit(root, Math.round(downX), Math.round(downY)));
                int x = Math.round(downX);
                int y = Math.round(downY);
                if (footer != null && footer.size() > 1 && counts(footer.get(1)) && contains(footer.get(1), x, y)) {
                    countTap = true;
                    countLike = new WeakReference<>(footer.get(0));
                }
            }
            activeTimeout = directLike && isOnLikeButton(root, Math.round(downX), Math.round(downY))
                    ? Math.max(0, Settings.LIKE_LONG_PRESS_TIMEOUT.get())
                    : ViewConfiguration.getLongPressTimeout();
            main().postDelayed(FIRE, activeTimeout);
            return;
        }
        if (action == MotionEvent.ACTION_UP && countTap && timing) {
            countTap = false;
            View like = countLike.get();
            countLike = new WeakReference<>(null);
            // Facebook's own click on the count would open its sheet, so the lift becomes a cancel.
            event.setAction(MotionEvent.ACTION_CANCEL);
            stop();
            if (like != null && like.performClick()) {
                countLikedAt = SystemClock.uptimeMillis();
                HookStatus.counted(FamilyNames.ASK_BEFORE_LIKE, COUNT_LIKED);
                Logger.printDebug(() -> "Feed long press: " + COUNT_LIKED + ", " + report(like));
            }
            return;
        }
        countTap = false;
        if (action == MotionEvent.ACTION_CANCEL) countHeld = false;
        if (swallowing) {
            // A hold that opened the reaction tray to pick from hands Like the rest of the gesture. The
            // one that opened the reactors list has nothing to hand it to: that sheet took the click.
            if (!countHeld) ReactionHold.forward(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                swallowing = false;
                countHeld = false;
            }
            event.setAction(MotionEvent.ACTION_CANCEL);
            return;
        }
        if (!timing) return;
        if (action == MotionEvent.ACTION_MOVE) {
            if (Math.hypot(event.getRawX() - downX, event.getRawY() - downY) > slop) stop();
        } else {
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                    && event.getEventTime() - event.getDownTime() >= activeTimeout) {
                HookStatus.counted(FAMILY, LIFTED_LATE);
                Logger.printDebug(() -> "Feed long press: " + LIFTED_LATE);
            }
            stop();
        }
    }

    private static void fire() {
        if (!timing) return;
        timing = false;
        View root = pressedRoot.get();
        pressedRoot = new WeakReference<>(null);
        try {
            if (root == null) return;
            boolean comments = Settings.LONG_PRESS_OPENS_COMMENTS.get() || ReactionHold.on();
            boolean directLike = Settings.DIRECT_LIKE_ON_CLICK.get();
            boolean select = Settings.SELECT_POST_TEXT.get();
            if (!comments && !select && !directLike) return;
            HookStatus.counted(FAMILY, TIMED);
            // A call, a task switch or a dialog that took the window mid-press leaves it alone.
            if (!root.isAttachedToWindow() || !root.hasWindowFocus()) {
                passed(LOST_FOCUS, root);
                return;
            }
            // Facebook copies a post's text on its own long press. Whatever a hold copies opens to
            // select once the copy lands, and a hold that copies nothing opens nothing.
            if (select) PostTextSelect.armed();
            if (!comments && !directLike) return;
            if (FeedVideoHold.takes(root, Math.round(downX), Math.round(downY))) {
                passed(ON_VIDEO, root);
                return;
            }
            View row = rowAt(root, Math.round(downX), Math.round(downY));
            if (row == null) {
                passed(passedOver, root);
                return;
            }
            List<View> footer = footerLine(row);
            if (footer != null) reportFooter(row);
            View comment = footer == null ? null : footer.get(1);
            // With Direct like on, a hold on Like or on the reaction count beside it opens the tray.
            boolean holdingLike = directLike && footer != null
                    && (contains(footer.get(0), Math.round(downX), Math.round(downY))
                    || (footer.size() > 1 && counts(footer.get(1))
                    && contains(footer.get(1), Math.round(downX), Math.round(downY))));
            // The photo and the name line sit above the footer, so a hold on the footer's own
            // buttons or on anything under it stays Facebook's (except Like when Direct like is on).
            if (!holdingLike && comment != null && Math.round(downY) >= topOf(comment)) {
                passed(ON_FOOTER, root);
                return;
            }
            if (!holdingLike && !comments) {
                return;
            }
            // On 586 the profile picture and the menu button take a tap and no long press, so a hold
            // on one lifts into its tap. A photo, even an album's tile, is far wider.
            if (!holdingLike) {
                View pressed = hit(root, Math.round(downX), Math.round(downY));
                if (pressed != null && pressed.isClickable() && !pressed.isLongClickable()
                        && pressed.getWidth() * BUTTON < row.getWidth()) {
                    passed(ON_BUTTON, root);
                    return;
                }
            }
            // A feed photo and a feed video each have their own Hold to react switch. With the one
            // for what's held off, the hold opens comments, or stays Facebook's with that off too.
            // With Direct like on, a long press on the Like button opens the reaction tray so the
            // reaction picker/likers list stays reachable.
            if (holdingLike && footer.size() > 1 && counts(footer.get(1))
                    && contains(footer.get(1), Math.round(downX), Math.round(downY))) {
                // A hold on the reaction count opens the reactors list, the sheet the count's own tap
                // opens. That tap is what Direct like redirects, so this one click is let through.
                View count = footer.get(1);
                cancelLongPresses(root, row);
                swallowing = true;
                countHeld = true;
                countListAt = SystemClock.uptimeMillis();
                if (!count.performClick()) {
                    countListAt = 0L;
                    swallowing = false;
                    countHeld = false;
                    passed(COUNT_LIST, root);
                    return;
                }
                HookStatus.counted(FamilyNames.ASK_BEFORE_LIKE, COUNT_LIST);
                Logger.printDebug(() -> "Feed long press: " + COUNT_LIST + ", " + report(count));
                return;
            }
            if (holdingLike) {
                reacting = true;
            } else {
                reacting = ReactionHold.on(FeedVideoHold.videoUnder(root, Math.round(downX), Math.round(downY)));
            }
            if (!reacting && !Settings.LONG_PRESS_OPENS_COMMENTS.get()) {
                passed(REACT_OFF, root);
                return;
            }
            HookStatus.counted(FAMILY, HELD);
            if (footer == null) {
                // Litho mounts only what's on screen, so a post running past the bottom of the feed
                // has no footer yet. Scrolling it up by what's under brings the footer in.
                View list = (View) row.getParent();
                int under = under(row);
                if (under <= 0 || !list.canScrollVertically(1)) {
                    noButton(row);
                    return;
                }
                cancelLongPresses(root, row);
                swallowing = true;
                list.scrollBy(0, under);
                HookStatus.counted(FAMILY, SCROLLED);
                Logger.printDebug(() -> "Feed long press: " + SCROLLED + ", " + under + " px");
                openOnceShown(row, presses, SHOW_TRIES);
                return;
            }
            cancelLongPresses(root, row);
            if (act(row, footer)) swallowing = true;
        } catch (Throwable failure) {
            HookStatus.threw(FAMILY, "feed long press", failure);
        }
    }

    /**
     * Does what the hold on [row] is for, given its [footer] line in reading order: opens the post's
     * reaction tray when the hold reacts, its comments otherwise. Says whether it happened.
     */
    private static boolean act(View row, List<View> footer) {
        return reacting ? ReactionHold.start(footer.get(0), row, downY) : open(footer.get(1));
    }

    /** Logs the footer line [footer] under [row] names, so a hold's report shows what a Like was taken to be. */
    static void reportFooter(View row) {
        Logger.printDebug(() -> "Feed long press: footer of " + report(row) + " is " + footerReport(row));
    }

    /** The photo's own long press was timed from the same touch, so it would run next: cancels it. */
    private static void cancelLongPresses(View root, View row) {
        for (View on = hit(root, Math.round(downX), Math.round(downY)); on != null && on != row.getParent();
                on = on.getParent() instanceof View ? (View) on.getParent() : null) {
            on.cancelLongPress();
        }
    }

    /** Clicks [comment], counting it, and says whether it took the click. */
    private static boolean open(View comment) {
        sheetDue = SystemClock.uptimeMillis() + SHEET_WAIT;
        if (!comment.performClick()) {
            sheetDue = 0L;
            HookStatus.threw(FAMILY, "feed long press", new IllegalStateException("the Comment button took no click"));
            return false;
        }
        HookStatus.counted(FAMILY, OPENED);
        Logger.printDebug(() -> "Feed long press: " + OPENED);
        return true;
    }

    /**
     * Injection point, at each return of the constructor that builds the comment sheet's parameters:
     * whether the sheet raises the keyboard when it first loads, [asked] being what Facebook set. The
     * first sheet that asks for it within a moment of a hold clicking Comment gets no keyboard, so
     * it opens to read; every other sheet keeps Facebook's answer.
     */
    public static boolean keyboardOnFirstLoad(boolean asked) {
        try {
            long due = sheetDue;
            if (!asked || due == 0L) return asked;
            sheetDue = 0L;
            if (SystemClock.uptimeMillis() > due) return true;
            HookStatus.counted(FAMILY, KEYBOARD_DOWN);
            Logger.printDebug(() -> "Feed long press: " + KEYBOARD_DOWN);
            return false;
        } catch (Throwable failure) {
            HookStatus.threw(FAMILY, "feed long press keyboard", failure);
            return asked;
        }
    }

    /**
     * Does what the hold on [row], just scrolled up, is for once its footer is mounted, looking again
     * [tries] more times on later frames. A new press or a row taken off the screen stops it.
     */
    private static void openOnceShown(View row, int press, int tries) {
        try {
            if (press != presses || !row.isAttachedToWindow()) return;
            List<View> footer = footerLine(row);
            if (footer != null) {
                act(row, footer);
            } else if (tries > 0) {
                main().postDelayed(() -> openOnceShown(row, press, tries - 1), SHOW_WAIT);
            } else {
                noButton(row);
            }
        } catch (Throwable failure) {
            HookStatus.threw(FAMILY, "feed long press", failure);
        }
    }

    /** Counts a held post with no footer line and logs what the row held, for a phone's report. */
    private static void noButton(View row) {
        HookStatus.counted(FAMILY, NO_BUTTON);
        List<View> clickables = new ArrayList<>();
        collect(row, clickables);
        int under = under(row);
        Logger.printDebug(() -> "Feed long press: " + NO_BUTTON + ", " + clickables.size() + " clickable, row "
                + row.getHeight() + " px tall, " + Math.max(0, under) + " px under the feed");
    }

    /** How far [row] runs past the bottom of its list, in pixels; zero or less when it ends on screen. */
    private static int under(View row) {
        View list = (View) row.getParent();
        return topOf(row) + row.getHeight() - topOf(list) - list.getHeight();
    }

    /** Counts [why] the hold was left to Facebook and logs it with the view under the finger in [root]. */
    private static void passed(String why, View root) {
        HookStatus.counted(FAMILY, why);
        View under = hit(root, Math.round(downX), Math.round(downY));
        Logger.printDebug(() -> "Feed long press: " + why + ", at "
                + (under == null ? "nothing" : under.getClass().getName() + " " + under.getWidth() + "x" + under.getHeight()
                + (under.isLongClickable() ? " long-clickable" : "")));
    }

    /**
     * Whether the press being timed is still down and has been for about the long-press time.
     * Facebook's own long press on a post's text can copy it just before this press's timer arms
     * the box, and that copy belongs to the hold all the same.
     */
    static boolean heldLong() {
        return timing && SystemClock.uptimeMillis() - downAt >= ViewConfiguration.getLongPressTimeout() - HELD_SLACK;
    }

    private static void stop() {
        timing = false;
        pressedRoot = new WeakReference<>(null);
        if (main != null) main.removeCallbacks(FIRE);
    }

    private static Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    /**
     * The feed row under the screen point ([x], [y]) inside [root], or null when the press there is
     * Facebook's: on something with its own long press other than the photo, inside a carousel,
     * pager or scroller, on a full-size page, or in no list at all. A null leaves the reason in
     * {@link #passedOver}.
     */
    @Nullable
    static View rowAt(View root, int x, int y) {
        passedOver = null;
        View view = hit(root, x, y);
        if (view instanceof SeekBar) return pass(ON_BAR);
        View picture = null;
        while (view != null) {
            if (view.isLongClickable()) {
                // On the S22 the post's photo has a long press that shows nothing. It's still the
                // photo when it's the only one on the path, draws no text and shows as wide as the
                // row, or nearly so inside a shared post's box.
                if (picture != null) return pass(OWN_LONG_PRESS);
                picture = view;
            }
            ViewParent parent = view.getParent();
            if (!(parent instanceof View)) return pass(NO_LIST);
            View up = (View) parent;
            if (isNamed(up, LIST)) {
                if (!up.canScrollVertically(1) && !up.canScrollVertically(-1)) return pass(STILL_LIST);
                if (isPage(view, (ViewGroup) up)) return pass(FULL_PAGE);
                if (picture != null) {
                    Boolean text = drawsText(picture);
                    if (Boolean.TRUE.equals(text)) return pass(ON_TEXT);
                    int shown = shownWidth(picture, view);
                    boolean inset = Boolean.FALSE.equals(text) && shown * 10 >= view.getWidth() * 9;
                    if (shown < view.getWidth() && !inset) return pass(NARROW_LONG_PRESS);
                }
                return view;
            }
            if (isScroller(up)) return pass(SCROLLER);
            view = up;
        }
        return pass(NO_LIST);
    }

    /**
     * Whether [row] is a page of [list], not a post. A page fills the list, or on the Reels tab
     * leaves a strip of the next reel showing under it: nearly as tall as the list and the very
     * same size as the row next to it.
     */
    private static boolean isPage(View row, ViewGroup list) {
        if (row.getWidth() != list.getWidth()) return false;
        if (row.getHeight() == list.getHeight()) return true;
        if (row.getHeight() > list.getHeight() || row.getHeight() * 10 < list.getHeight() * 9) return false;
        for (int i = 0; i < list.getChildCount(); i++) {
            View other = list.getChildAt(i);
            if (other != row && other.getWidth() == row.getWidth() && other.getHeight() == row.getHeight()) return true;
        }
        return false;
    }

    @Nullable
    private static View pass(String why) {
        passedOver = why;
        return null;
    }

    /**
     * Whether [view] or a view inside it draws text: true when a Litho host there lists text it
     * draws or a TextView is there, false when [view] is a Litho host and nothing inside draws
     * text, and null when [view]'s text can't be read.
     */
    @Nullable
    static Boolean drawsText(View view) {
        Boolean own = textContent(view);
        if (own == null) return null;
        return own || holdsText(view);
    }

    /** Whether a view inside [view] draws text, as {@link #drawsText} reads it. */
    private static boolean holdsText(View view) {
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView || Boolean.TRUE.equals(textContent(child)) || holdsText(child)) return true;
        }
        return false;
    }

    /** Whether the Litho host [view] lists text it draws, or null when it isn't one or the list can't be read. */
    @Nullable
    private static Boolean textContent(View view) {
        try {
            Object content = view.getClass().getMethod("getTextContent").invoke(view);
            return content instanceof List ? !((List<?>) content).isEmpty() : null;
        } catch (ReflectiveOperationException | SecurityException e) {
            return null;
        }
    }

    /**
     * How wide [view] shows inside [row]: its span cut to each parent's on the way up. The post
     * text's host is as wide as the row but hangs past the margins of the box it sits in.
     */
    private static int shownWidth(View view, View row) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        int left = at[0];
        int right = at[0] + view.getWidth();
        for (ViewParent parent = view.getParent(); parent instanceof View; parent = parent.getParent()) {
            View up = (View) parent;
            up.getLocationOnScreen(at);
            left = Math.max(left, at[0]);
            right = Math.min(right, at[0] + up.getWidth());
            if (up == row) break;
        }
        return Math.max(0, right - left);
    }

    /**
     * The view at the screen point ([x], [y]) in [view] that the window gives the touch to: the last
     * drawn first, passing over whatever takes no touches, as Android does. On the S22 an empty frame
     * as big as the feed is drawn over it and takes nothing, so the deepest view there is never the
     * post. With nothing there that takes a touch, the deepest view.
     */
    @Nullable
    static View hit(View view, int x, int y) {
        View taker = taker(view, x, y);
        return taker != null ? taker : deepest(view, x, y);
    }

    /** The view at ([x], [y]) in [view] that takes the touch, or null when nothing there does. */
    @Nullable
    private static View taker(View view, int x, int y) {
        if (view.getVisibility() != View.VISIBLE || !contains(view, x, y)) return null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = taker(group.getChildAt(i), x, y);
                if (found != null) return found;
            }
        }
        // A bar reads its touches itself, with neither flag set.
        if (view.isClickable() || view.isLongClickable() || view instanceof SeekBar) return view;
        // A list or scroller takes a press anywhere in it to drag, so its own view under the finger counts.
        return isNamed(view, LIST) || isScroller(view) ? deepest(view, x, y) : null;
    }

    /** The deepest shown view at ([x], [y]) in [view], the last drawn first. */
    @Nullable
    private static View deepest(View view, int x, int y) {
        if (view.getVisibility() != View.VISIBLE || !contains(view, x, y)) return null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = deepest(group.getChildAt(i), x, y);
                if (found != null) return found;
            }
        }
        return view;
    }

    /** [row]'s Comment button: the second in reading order of its lowest footer line, or null. */
    @Nullable
    static View commentButton(View row) {
        List<View> footer = footerLine(row);
        return footer == null ? null : footer.get(1);
    }

    /** [row]'s Like button: the first in reading order of its lowest footer line, or null. */
    @Nullable
    public static View likeButton(View row) {
        List<View> footer = footerLine(row);
        return footer == null ? null : footer.get(0);
    }

    /** The feed row containing [view] inside a scrolling list, or null. */
    @Nullable
    public static View rowOf(@Nullable View view) {
        while (view != null) {
            ViewParent parent = view.getParent();
            if (!(parent instanceof View)) return null;
            View up = (View) parent;
            if (isNamed(up, LIST)) return view;
            if (isScroller(up)) return null;
            view = up;
        }
        return null;
    }

    /**
     * The Like button of the post [view] is drawn in, climbing to the first parent whose footer has
     * a line of buttons (Like, Comment, Share) and taking its first. Null when no footer line is
     * above [view] short of a list or a scroller: the buttons are inside the post, so a tap on any of
     * them, on the count above them or on the footer's own spacing finds one. That is the same line a
     * hold on the post acts on, which is why it doesn't trust a list's item to be the row.
     */
    @Nullable
    public static View likeButtonAbove(@Nullable View view) {
        List<View> footer = footerAbove(view);
        return footer == null ? null : footer.get(0);
    }

    /** [view]'s post's footer line in reading order, or null. */
    @Nullable
    private static List<View> footerAbove(@Nullable View view) {
        for (int depth = 0; view != null && depth < ABOVE_DEPTH; depth++) {
            if (isNamed(view, LIST) || isScroller(view)) return null;
            List<View> footer = footerLine(view);
            if (footer != null) return footer;
            ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /**
     * Whether [view] names itself with a number, as the reaction count does ("923 reactions"): the
     * button right after Like is the count only when it holds one, and Comment's label never does.
     */
    private static boolean counts(View view) {
        CharSequence said = words(view);
        if (said == null) return false;
        for (int i = 0; i < said.length(); i++) if (Character.isDigit(said.charAt(i))) return true;
        return false;
    }

    /**
     * Whether a hold just asked Facebook to open the reactors list from a reaction count, once: that
     * click is Facebook's to open, not Direct like's to turn into a like.
     */
    public static boolean countListJustNow() {
        long asked = countListAt;
        countListAt = 0L;
        return asked != 0L && SystemClock.uptimeMillis() - asked < COUNT_ONE_TAP;
    }

    /** Whether this app liked a post through a reaction count within the last moment. */
    public static boolean countLikedJustNow() {
        long liked = countLikedAt;
        return liked != 0L && SystemClock.uptimeMillis() - liked < COUNT_ONE_TAP;
    }

    /** What [view] says for a screen reader, or null. Never throws. */
    @Nullable
    private static CharSequence words(View view) {
        CharSequence said = view.getContentDescription();
        if (said != null) return said;
        try {
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            if (info != null) return info.getText() == null ? info.getContentDescription() : info.getText();
        } catch (Throwable ignored) {
            // A view that can't describe itself is named by its class and size alone.
        }
        return null;
    }

    /** The Like button of the feed row under the last touch down, or null. */
    @Nullable
    public static View lastTappedLikeButton() {
        View root = lastRoot.get();
        if (root == null) return null;
        View tapped = hit(root, Math.round(downX), Math.round(downY));
        View row = rowOf(tapped);
        View like = row == null ? null : likeButton(row);
        return like != null ? like : likeButtonAbove(tapped);
    }

    /**
     * [view] named for a diagnostic report: its class, size, place on screen, whether it takes a
     * click, and the words it gives a screen reader. Never throws.
     */
    public static String report(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        CharSequence said = words(view);
        return view.getClass().getSimpleName() + " " + view.getWidth() + "x" + view.getHeight()
                + "@" + at[0] + "," + at[1] + (view.isClickable() ? " clickable" : "")
                + (said == null ? "" : " said=\"" + said + "\"");
    }

    /** [row]'s footer line, each button named by {@link #report}, or "none". */
    public static String footerReport(View row) {
        List<View> footer = footerLine(row);
        if (footer == null) return "none";
        StringBuilder said = new StringBuilder();
        for (View view : footer) {
            if (said.length() > 0) said.append(" | ");
            said.append(report(view));
        }
        return said.toString();
    }

    /**
     * [row]'s lowest footer line in reading order: three or more clickable views sharing one top and
     * bottom, the first three touching. Null when it has none.
     */
    @Nullable
    static List<View> footerLine(View row) {
        List<View> clickables = new ArrayList<>();
        collect(row, clickables);
        Map<Long, List<View>> lines = new LinkedHashMap<>();
        for (View view : clickables) {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            long key = ((long) at[1] << 32) | ((at[1] + view.getHeight()) & 0xffffffffL);
            List<View> line = lines.get(key);
            if (line == null) lines.put(key, line = new ArrayList<>());
            line.add(view);
        }
        boolean rtl = row.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        List<View> found = null;
        int lowest = Integer.MIN_VALUE;
        for (List<View> line : lines.values()) {
            if (line.size() < FOOTER) continue;
            List<int[]> spans = new ArrayList<>();
            for (View view : line) {
                int[] at = new int[2];
                view.getLocationOnScreen(at);
                spans.add(new int[] {at[0], at[0] + view.getWidth(), at[1] + view.getHeight(), spans.size()});
            }
            spans.sort((a, b) -> rtl ? Integer.compare(b[1], a[1]) : Integer.compare(a[0], b[0]));
            boolean touching = true;
            for (int i = 1; i < FOOTER && touching; i++) {
                int gap = rtl ? spans.get(i - 1)[0] - spans.get(i)[1] : spans.get(i)[0] - spans.get(i - 1)[1];
                touching = Math.abs(gap) <= TOUCHING;
            }
            int bottom = spans.get(0)[2];
            if (touching && bottom > lowest) {
                lowest = bottom;
                found = new ArrayList<>();
                for (int[] span : spans) found.add(line.get(span[3]));
            }
        }
        return found;
    }

    /**
     * The shown clickable views under [group], innermost: a clickable view holding clickable views
     * gives way to them, as the S22's footer bar does to its buttons. Nested lists and scrollers
     * aren't searched.
     */
    private static void collect(View group, List<View> into) {
        if (!(group instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) group;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() <= 0 || child.getHeight() <= 0) continue;
            if (isScroller(child) || isNamed(child, LIST)) continue;
            int before = into.size();
            collect(child, into);
            if (child.isClickable() && into.size() == before) into.add(child);
        }
    }

    private static int topOf(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return at[1];
    }

    private static boolean contains(View view, int x, int y) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return x >= at[0] && x < at[0] + view.getWidth() && y >= at[1] && y < at[1] + view.getHeight();
    }

    static boolean isScroller(View view) {
        return view instanceof ScrollView || view instanceof HorizontalScrollView || isNamed(view, PAGER);
    }

    /** Whether [view]'s class or one it extends is named [name]. */
    static boolean isNamed(View view, String name) {
        for (Class<?> type = view.getClass(); type != null && type != View.class; type = type.getSuperclass()) {
            if (type.getName().equals(name)) return true;
        }
        return false;
    }

    private static boolean isOnLikeButton(View root, int x, int y) {
        View row = rowAt(root, x, y);
        if (row == null) return false;
        List<View> footer = footerLine(row);
        return footer != null && contains(footer.get(0), x, y);
    }

    /** For tests: forgets the press being timed and the gesture being cancelled. */
    static void reset() {
        stop();
        countTap = false;
        countHeld = false;
        countListAt = 0L;
        countLike = new WeakReference<>(null);
        countLikedAt = 0L;
        lastRoot = new WeakReference<>(null);
        activeTimeout = 0L;
        swallowing = false;
        reacting = false;
        passedOver = null;
        sheetDue = 0L;
        ReactionHold.reset();
    }
}
