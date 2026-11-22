package com.damum.daycaretemi.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.R;

import java.util.List;

/**
 * 메뉴 카드를 격자로 그린다 (메인화면 기능, 게임 목록 공통). 항목 수가 늘면 줄이 자동으로 늘어난다.
 * 카드를 누르면 target Activity를 열고, target이 없으면 "준비 중" 안내를 띄운다.
 */
public final class MenuGrid {

    private MenuGrid() {}

    public static void render(Activity activity, LinearLayout container, List<MenuItem> items, int columns) {
        container.removeAllViews();
        container.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(activity, 24);
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                // 칸 수만큼 비율을 잡고 가운데 정렬 → 덜 찬 줄은 카드 크기는 같고 가운데로 모인다
                row.setWeightSum(columns);
                row.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
                if (i > 0) rp.topMargin = gap;
                container.addView(row, rp);
            }
            row.addView(card(activity, items.get(i)), cell(i % columns == 0 ? 0 : gap));
        }
    }

    private static LinearLayout.LayoutParams cell(int leftMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        p.leftMargin = leftMargin;
        return p;
    }

    private static View card(Activity activity, MenuItem item) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        int pad = dp(activity, 20);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(rounded(activity, item.color));
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription(item.title + (item.isReady() ? "" : ", 준비 중"));
        if (!item.isReady()) card.setAlpha(0.6f);

        TextView icon = text(activity, item.icon, 72, false);
        card.addView(icon);

        TextView title = text(activity, item.title, 34, true);
        title.setPadding(0, dp(activity, 12), 0, 0);
        card.addView(title);

        String sub = item.isReady() ? item.subtitle : "준비 중이에요";
        if (sub != null && !sub.isEmpty()) {
            TextView subtitle = text(activity, sub, 18, false);
            subtitle.setTextColor(ContextCompat.getColor(activity, R.color.ink_soft));
            subtitle.setPadding(0, dp(activity, 6), 0, 0);
            card.addView(subtitle);
        }

        card.setOnClickListener(v -> {
            if (item.isReady()) {
                activity.startActivity(new Intent(activity, item.target));
            } else {
                Toast.makeText(activity, item.title + "은(는) 준비 중이에요.", Toast.LENGTH_SHORT).show();
            }
        });
        return card;
    }

    private static TextView text(Activity activity, String s, int sp, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(ContextCompat.getColor(activity, R.color.ink));
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    /** 둥근 모서리 배경 + 누를 때 물결 효과 */
    private static RippleDrawable rounded(Activity activity, int color) {
        float radius = dp(activity, 32);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(0x33000000), shape, mask);
    }

    static int dp(Activity activity, int dp) {
        return Math.round(dp * activity.getResources().getDisplayMetrics().density);
    }
}
