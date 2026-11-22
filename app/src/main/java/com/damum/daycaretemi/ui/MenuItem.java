package com.damum.daycaretemi.ui;

import android.app.Activity;

/** 메뉴 카드 하나 (메인화면 기능, 게임 목록 등). target이 null이면 "준비 중"으로 표시한다. */
public final class MenuItem {

    /** 카드 위쪽 큰 그림 문자. temi(Android 6)에서 보이도록 Unicode 6.0 이모지만 쓴다 */
    public final String icon;
    public final String title;
    public final String subtitle;
    /** 카드 배경색 (밝은 색 권장, 글자는 진한 색) */
    public final int color;
    public final Class<? extends Activity> target;

    public MenuItem(String icon, String title, String subtitle, int color, Class<? extends Activity> target) {
        this.icon = icon;
        this.title = title;
        this.subtitle = subtitle;
        this.color = color;
        this.target = target;
    }

    public boolean isReady() {
        return target != null;
    }
}
