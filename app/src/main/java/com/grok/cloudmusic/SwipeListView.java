/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.ListView;

/**
 * 微信式左滑：行内容跟手左移，露出红色「删除」底板；再点底板删除。
 * 注意：ListView 自己会消费 DOWN，onInterceptTouchEvent 收不到后续 MOVE，
 * 所以手势判定放在 onTouchEvent 里，横向滑动成立时先给 ListView 发一个 CANCEL 取消点击。
 */
public class SwipeListView extends ListView {

    private static final int ACTION_WIDTH_DP = 92;
    private static final int VELOCITY_DP = 900;

    private final int touchSlop;
    private final float velocityLimit;

    private float downX;
    private float downY;
    private boolean swiping;
    private boolean suppressClick;

    private View dragContent;
    private View dragAction;
    private float dragStartOffset;

    private View openRow;
    private View openContent;
    private View openAction;

    private View pressedView;
    private VelocityTracker velocity;

    public SwipeListView(Context context) {
        this(context, null);
    }

    public SwipeListView(Context context, AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        velocityLimit = VELOCITY_DP * context.getResources().getDisplayMetrics().density;
        setLongClickable(false);
    }

    /** 收起当前打开的行（切换页、刷新列表、开始滚动时调用）。 */
    public void closeOpen(boolean animate) {
        if (openContent == null) {
            return;
        }
        final View content = openContent;
        final View action = openAction;
        openRow = null;
        openContent = null;
        openAction = null;
        content.animate().translationX(0f)
                .setDuration(animate ? 180 : 0)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (content.getTranslationX() == 0f && content != openContent) {
                            action.setVisibility(View.INVISIBLE);
                        }
                    }
                }).start();
    }

    public boolean hasOpen() {
        return openContent != null;
    }

    /**
     * 手指落在列表里时，禁止外层 ViewPager2 的 RecyclerView 抢横向手势。
     * 翻页走顶部标签栏/标题栏的假拖拽；列表里的横向手势归行自己（左滑删除）。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            downY = ev.getY();
            swiping = false;
            dragContent = null;
            dragAction = null;
            suppressClick = false;
            startVelocity(ev);
            if (openContent != null) {
                int pos = pointToPosition((int) ev.getX(), (int) ev.getY());
                View row = pos == INVALID_POSITION ? null : getChildAt(pos - getFirstVisiblePosition());
                if (row != null && row == openRow) {
                    suppressClick = true;   // 点开着的这一行：只收起，不播放
                } else {
                    closeOpen(true);
                }
            }
            press(rowAt(ev), true);
            return super.onTouchEvent(ev);
        }
        if (action == MotionEvent.ACTION_MOVE) {
            trackVelocity(ev);
            if (!swiping && dragContent == null) {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                    startDrag(ev, dx);
                }
            }
            if (swiping) {
                float offset = dragStartOffset + (ev.getX() - downX);
                int max = actionWidth();
                if (offset > 0f) {
                    offset = 0f;
                }
                if (offset < -max) {
                    offset = -max;
                }
                dragContent.setTranslationX(offset);
                return true;
            }
            return super.onTouchEvent(ev);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            press(null, false);
            if (swiping) {
                trackVelocity(ev);
                settle(action == MotionEvent.ACTION_UP);
                recycleVelocity();
                return true;
            }
            boolean handled = super.onTouchEvent(ev);
            recycleVelocity();
            return handled;
        }
        return super.onTouchEvent(ev);
    }

    private View rowAt(MotionEvent ev) {
        int pos = pointToPosition((int) ev.getX(), (int) ev.getY());
        if (pos == INVALID_POSITION) {
            return null;
        }
        return getChildAt(pos - getFirstVisiblePosition());
    }

    private void press(View row, boolean down) {
        View content = null;
        if (row != null) {
            content = row.findViewById(R.id.swipe_content);
        }
        if (pressedView != null && pressedView != content) {
            pressedView.setForeground(null);
        }
        pressedView = down ? content : null;
        if (content != null) {
            content.setForeground(down ? new ColorDrawable(0x0F000000) : null);
        }
    }

    private void startDrag(MotionEvent ev, float dx) {
        int pos = pointToPosition((int) downX, (int) downY);
        if (pos == INVALID_POSITION) {
            return;
        }
        View row = getChildAt(pos - getFirstVisiblePosition());
        if (row == null) {
            return;
        }
        View content = row.findViewById(R.id.swipe_content);
        View action = row.findViewById(R.id.swipe_action);
        if (content == null || action == null) {
            return;
        }
        if (dx > 0 && row != openRow) {
            return;   // 只有已打开的行能右滑收起
        }
        // 让 ListView 自己取消这次触摸（否则抬手会当点击播放）
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.onTouchEvent(cancel);
        cancel.recycle();
        press(null, false);

        if (row != openRow) {
            closeOpen(true);
            openRow = row;
            openContent = content;
            openAction = action;
        }
        dragContent = content;
        dragAction = action;
        dragStartOffset = content.getTranslationX();
        action.setVisibility(View.VISIBLE);
        swiping = true;
    }

    private int actionWidth() {
        if (dragAction != null && dragAction.getWidth() > 0) {
            return dragAction.getWidth();
        }
        return Glass.dp(getContext(), ACTION_WIDTH_DP);
    }

    private void settle(boolean fromUp) {
        if (dragContent == null) {
            swiping = false;
            return;
        }
        final View content = dragContent;
        final View action = dragAction;
        int max = actionWidth();
        float offset = content.getTranslationX();
        float vx = velocity == null ? 0f : velocity.getXVelocity();
        boolean open;
        if (fromUp && Math.abs(vx) > velocityLimit) {
            open = vx < 0f;
        } else {
            open = offset < -max * 0.42f;
        }
        content.animate().translationX(open ? -max : 0f)
                .setDuration(160)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (content.getTranslationX() == 0f && content != openContent) {
                            action.setVisibility(View.INVISIBLE);
                        }
                    }
                }).start();
        if (!open) {
            if (openContent == content) {
                openRow = null;
                openContent = null;
                openAction = null;
            }
        } else {
            openContent = content;
            openAction = action;
            openRow = rowAtPositionDrag();
        }
        dragContent = null;
        dragAction = null;
        swiping = false;
    }

    private View rowAtPositionDrag() {
        int pos = pointToPosition((int) downX, (int) downY);
        if (pos == INVALID_POSITION) {
            return null;
        }
        return getChildAt(pos - getFirstVisiblePosition());
    }

    @Override
    public boolean performItemClick(View view, int position, long id) {
        if (suppressClick) {
            suppressClick = false;
            closeOpen(true);
            return true;
        }
        return super.performItemClick(view, position, id);
    }

    private void startVelocity(MotionEvent ev) {
        if (velocity == null) {
            velocity = VelocityTracker.obtain();
        } else {
            velocity.clear();
        }
        velocity.addMovement(ev);
    }

    private void trackVelocity(MotionEvent ev) {
        if (velocity != null) {
            velocity.addMovement(ev);
        }
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }
}
