package com.damum.daycaretemi.meal;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.R;
import com.damum.daycaretemi.ui.MenuGrid;
import com.damum.daycaretemi.ui.MenuItem;

import java.util.Arrays;
import java.util.List;

/**
 * 배식 방식 선택 (메인화면의 "배식"에서 진입).
 * <ul>
 *   <li>식탁 순회(기본): 저장된 식탁 위치를 순서대로 한 번씩 → 중복 배식 없음 ({@link TableServingActivity})</li>
 *   <li>가까운 친구에게(보조): 사람을 찾아 다가가기. 아이를 구분하지 못해 받은 아이에게 다시 갈 수 있음 ({@link MealServingActivity})</li>
 * </ul>
 */
public final class ServingMenuActivity extends AppCompatActivity {

    private static final int COLUMNS = 2;

    private List<MenuItem> modes() {
        return Arrays.asList(
                new MenuItem("🍴", "식탁 순회", "식탁마다 한 번씩 · 추천",
                        ContextCompat.getColor(this, R.color.card_meal), TableServingActivity.class),
                new MenuItem("🚶", "가까운 친구에게", "몇 명에게만 줄 때",
                        ContextCompat.getColor(this, R.color.card_hide), MealServingActivity.class)
        );
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_serving_menu);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        MenuGrid.render(this, findViewById(R.id.serving_grid), modes(), COLUMNS);
    }
}
