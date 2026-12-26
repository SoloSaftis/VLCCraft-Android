// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.List;
import java.util.function.IntConsumer;

final class Home {
    private static final class ReturnTarget {
        final String label;
        final int setting;
        ReturnTarget(String label, int setting) {
            this.label = label;
            this.setting = setting;
        }
    }

    private final Activity activity;
    private final float density;

    static void show(Activity a, FrameLayout root, String message, List<String> labels,
                     List<Runnable> actions, int discIndex, int firstSetting, int focus, IntConsumer selected) {
        new Home(a).render(root, message, labels, actions, discIndex, firstSetting, focus, selected);
    }

    private Home(Activity a) {
        activity = a;
        density = a.getResources().getDisplayMetrics().density;
    }

    private int dp(float n) { return Math.round(n * density); }

    private TextView text(String label, float size, int color) {
        TextView v = new TextView(activity);
        v.setText(label);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private void heading(LinearLayout column, String name) {
        TextView label = text(name, 13, Theme.p.muted);
        label.setLetterSpacing(.12f);
        label.setPadding(0,dp(24),0,dp(12));
        column.addView(label,-1,-2);
    }

    private void render(FrameLayout root, String message, List<String> labels,
                        List<Runnable> actions, int discIndex, int firstSetting, int focus, IntConsumer selected) {
        root.removeAllViews();
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TR_BL,
            new int[]{Theme.p.panel, Theme.p.base}));
        boolean touch = TouchControls.enabled(activity);
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(touch);
        scroll.setFillViewport(true);
        scroll.setFocusable(false);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(Math.min(52, activity.getResources().getConfiguration().screenWidthDp / 20f));
        if (touch) {
            column.setPadding(dp(16),dp(18),dp(16),dp(30));
            scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
                int side = Math.max(dp(16), (r-l-dp(820))/2);
                if (column.getPaddingLeft() != side)
                    column.setPadding(side, dp(18), side, dp(30));
            });
        } else column.setPadding(inset,dp(30),inset,dp(36));
        scroll.addView(column);
        root.addView(scroll);

        LinearLayout brand = new LinearLayout(activity);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView tiger = new ImageView(activity);
        tiger.setImageResource(R.drawable.tiger);
        brand.addView(tiger, dp(58),dp(58));
        TextView name = text("VLCCraft",31,Theme.p.text);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setLetterSpacing(-.035f);
        name.setPadding(dp(12),0,0,0);
        brand.addView(name, new LinearLayout.LayoutParams(0,-2,1));
        if (touch) {
            name.setSingleLine();
            name.setAutoSizeTextTypeUniformWithConfiguration(16,30,1,TypedValue.COMPLEX_UNIT_SP);
            brand.addView(new Wave(activity),dp(64),dp(42));
        } else brand.addView(new Wave(activity),dp(184),dp(50));
        column.addView(brand,-1,-2);
        if (message != null && !message.isEmpty()) {
            TextView status = text(message,16,Theme.p.accent);
            status.setPadding(0,dp(16),0,0);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            column.addView(status,-1,-2);
        }

        heading(column,"LOCAL PLAYBACK");
        LinearLayout sources = new LinearLayout(activity);
        sources.setClipChildren(false);
        column.addView(sources,-1,-2);
        LinearLayout second = touch ? new LinearLayout(activity) : sources;
        if (touch) {
            LinearLayout.LayoutParams rows = new LinearLayout.LayoutParams(-1,-2);
            rows.topMargin = dp(10);
            column.addView(second,rows);
        }
        int count = labels.size();
        View[] views = new View[count];
        for (int i = 0; i < count; i++) {
            final int index = i;
            boolean tile = i < 4;
            boolean settings = i >= firstSetting;
            String label = labels.get(i);
            LinearLayout v = new LinearLayout(activity);
            views[i] = v;
            v.setId(View.generateViewId());
            v.setFocusable(true);
            v.setClickable(true);
            v.setContentDescription(label);
            v.setOrientation(tile ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            v.setGravity(tile ? Gravity.START : Gravity.CENTER_VERTICAL);
            int pad = dp(touch ? 12 : tile ? 14 : 17);
            v.setPadding(pad,dp(touch ? 10 : tile ? 18 : 11),pad,dp(11));
            int symbol = tile ? i : settings ? 4 : i == discIndex ? 2 : 5;
            Icon icon = new Icon(activity, symbol);
            int edge = dp(tile ? (touch ? 30 : 40) : 24);
            v.addView(icon,edge,edge);
            TextView title = text(label, tile ? 16 : 17, Theme.p.text);
            title.setEllipsize(TextUtils.TruncateAt.END);
            if (touch && tile) {
                v.setMinimumHeight(dp(106));
                title.setMinLines(2);
                title.setMaxLines(3);
                title.setPadding(0,dp(6),0,0);
                v.addView(title,-1,-2);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,-1,1);
                if (i % 2 != 0) lp.setMarginStart(dp(10));
                (i < 2 ? sources : second).addView(v,lp);
            } else if (tile) {
                title.setMaxLines(2);
                title.setGravity(Gravity.BOTTOM);
                title.setPadding(0,dp(10),0,0);
                v.addView(title,new LinearLayout.LayoutParams(-1,0,1));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,dp(136),1);
                if (i != 0) lp.leftMargin = dp(12);
                sources.addView(v,lp);
            } else {
                if (i == firstSetting) heading(column,"PLAYBACK SETTINGS");
                else if (i == 4) heading(column,"MORE SOURCES");
                if (touch) {
                    v.setMinimumHeight(dp(54));
                    title.setMaxLines(3);
                } else title.setSingleLine();
                title.setPadding(dp(14),0,dp(12),0);
                v.addView(title,new LinearLayout.LayoutParams(0,-2,1));
                v.addView(new Icon(activity,6),dp(18),dp(18));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,touch ? -2 : dp(54));
                lp.bottomMargin = dp(8);
                column.addView(v,lp);
            }

            v.setOnKeyListener((view,key,event) -> {
                int step = Math.max(1, scroll.getHeight() / dp(62) - 1);
                int next;
                switch (key) {
                    case KeyEvent.KEYCODE_MOVE_HOME: next = 0; break;
                    case KeyEvent.KEYCODE_MOVE_END: next = count-1; break;
                    case KeyEvent.KEYCODE_PAGE_UP:
                    case KeyEvent.KEYCODE_CHANNEL_UP: next = index - step < 4 ? 0 : index - step; break;
                    case KeyEvent.KEYCODE_PAGE_DOWN:
                    case KeyEvent.KEYCODE_CHANNEL_DOWN: next = Math.min(count-1, index < 4 ? 4 : index + step); break;
                    default: return false;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN) views[next].requestFocus();
                return true;
            });
            v.setOnClickListener(view -> {
                // Mounting a disc or adding local files shifts every following index.
                root.setTag(new ReturnTarget(label, settings ? count-index : 0));
                selected.accept(index);
                actions.get(index).run();
            });
            v.setOnFocusChangeListener((view, focused) -> {
                GradientDrawable panel = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    focused ? new int[]{Theme.p.selected, Theme.p.field} :
                    new int[]{Theme.p.field,Theme.p.panel});
                panel.setCornerRadius(dp(tile ? 15 : 10));
                panel.setStroke(dp(focused ? 2 : 1), focused ? Theme.p.accent : Theme.p.border);
                view.setBackground(panel);
                icon.paint.setColor(focused || tile ? Theme.p.accent : Theme.p.muted);
                icon.invalidate();
                if (tile && focused) {
                    if ((!touch || index >= 2) && count > 4 && views[4] != null)
                        views[4].setNextFocusUpId(view.getId());
                    // ScrollView first exposes only the tile. Also reveal the header when
                    // returning from a deep settings row, after focus scrolling has settled.
                    if (!touch || index < 2) view.post(() -> {
                        if (view.hasFocus() && view.isAttachedToWindow()) scroll.smoothScrollTo(0,0);
                    });
                }
            });
            v.getOnFocusChangeListener().onFocusChange(v,false);
        }
        for (int i = 0; i < count; i++) {
            if (touch && i < 4) {
                if (i >= 2) views[i].setNextFocusUpId(views[i-2].getId());
                if (i < 2) views[i].setNextFocusDownId(views[i+2].getId());
                else if (count > 4) views[i].setNextFocusDownId(views[4].getId());
            } else if (i < 4) {
                if (i > 0) views[i].setNextFocusLeftId(views[i-1].getId());
                if (i < 3) views[i].setNextFocusRightId(views[i+1].getId());
                if (count > 4) views[i].setNextFocusDownId(views[4].getId());
            } else {
                views[i].setNextFocusUpId(views[i == 4 ? (touch ? 2 : 0) : i-1].getId());
                if (i+1 < count) views[i].setNextFocusDownId(views[i+1].getId());
            }
        }
        if (root.getTag() instanceof ReturnTarget) {
            ReturnTarget target = (ReturnTarget) root.getTag();
            int restored = target.setting > 0 ? count - target.setting : labels.indexOf(target.label);
            if (restored >= 0) focus = restored;
        }
        if (count == 0) return;
        View target = views[Math.max(0, Math.min(focus,count-1))];
        target.requestFocus();
        // Restore a deep settings row after the first layout, including touch-only returns.
        if (focus >= 4) target.post(() -> {
            if (!target.isAttachedToWindow() || (!target.isInTouchMode() && !target.hasFocus())) return;
            target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
        });
    }

    private static final class Wave extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Wave(Context c) {
            super(c);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }
        @Override protected void onDraw(Canvas c) {
            float step = getWidth()/48f, middle = getHeight()/2f;
            paint.setStrokeWidth(step*.55f);
            for (int i=0; i<48; i++) {
                float x = (i+.5f)*step;
                double envelope = Math.sin(Math.PI*(i+.5)/48);
                float h = middle*(float)(.04 + .83*envelope*Math.abs(Math.cos(i*.26)*Math.sin(i*.63)));
                paint.setColor(Theme.p.accent);
                paint.setAlpha((int)(35 + 160*envelope));
                c.drawLine(x,middle-h,x,middle+h,paint);
            }
        }
    }

    private static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final int symbol;
        Icon(Context c, int symbol) {
            super(c);
            this.symbol = symbol;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.7f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(Theme.p.accent);
        }
        @Override protected void onDraw(Canvas c) {
            c.save();
            c.scale(getWidth()/24f,getHeight()/24f);
            shape.reset();
            switch (symbol) {
                case 0:
                    shape.moveTo(2,9); shape.lineTo(2,5); shape.quadTo(2,4,3,4);
                    shape.lineTo(9,4); shape.lineTo(11,6); shape.lineTo(20,6);
                    shape.quadTo(22,6,22,8); shape.lineTo(22,18); shape.quadTo(22,20,20,20);
                    shape.lineTo(4,20); shape.quadTo(2,20,2,18); shape.lineTo(2,9); shape.lineTo(22,9);
                    break;
                case 1:
                    c.drawRoundRect(2,4,22,20,3,3,paint);
                    shape.moveTo(10,8.5f); shape.lineTo(15.5f,12); shape.lineTo(10,15.5f); shape.close();
                    break;
                case 2:
                    c.drawCircle(12,12,10,paint); c.drawCircle(12,12,2.4f,paint);
                    c.drawArc(5,5,19,19,193,55,false,paint);
                    c.drawArc(5,5,19,19,13,55,false,paint);
                    break;
                case 3:
                    shape.moveTo(9,18); shape.lineTo(9,5); shape.lineTo(20,3); shape.lineTo(20,16);
                    shape.moveTo(9,9); shape.lineTo(20,7);
                    c.drawOval(3,15.5f,9,20.5f,paint); c.drawOval(14,13.5f,20,18.5f,paint);
                    break;
                case 4:
                    for (int i=0;i<3;i++) {
                        int y=5+7*i, x=i==1 ? 16 : 8;
                        c.drawLine(2,y,x-2.5f,y,paint); c.drawLine(x+2.5f,y,22,y,paint);
                        c.drawCircle(x,y,2.5f,paint);
                    }
                    break;
                case 5:
                    c.drawCircle(12,12,10,paint);
                    shape.moveTo(10,8); shape.lineTo(16,12); shape.lineTo(10,16); shape.close();
                    break;
                default:
                    shape.moveTo(9,5); shape.lineTo(16,12); shape.lineTo(9,19);
            }
            c.drawPath(shape,paint);
            c.restore();
        }
    }
}
