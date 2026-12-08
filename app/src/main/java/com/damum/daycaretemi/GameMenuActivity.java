package com.damum.daycaretemi;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.cleanup.CleanupGameActivity;
import com.damum.daycaretemi.game.HideAndSeekActivity;
import com.damum.daycaretemi.play.MemoryGameActivity;
import com.damum.daycaretemi.ui.MenuGrid;
import com.damum.daycaretemi.ui.MenuItem;

import java.util.Arrays;
import java.util.List;

/**
 * 게임 화면 (메인화면의 "게임"에서 진입): 지금까지 만든 게임 목록.
 * <p><b>게임 추가:</b> {@link #games()}에 MenuItem 한 줄을 추가한다.
 */
public final class GameMenuActivity extends AppCompatActivity {

    private static final int COLUMNS = 3;

    private List<MenuItem> games() {
        return Arrays.asList(
                new MenuItem("🙈", "숨바꼭질", "테미가 친구들을 찾아요",
                        ContextCompat.getColor(this, R.color.card_hide), HideAndSeekActivity.class),
                new MenuItem("🃏", "기억·이야기 놀이", "그림을 기억해요 · 5문제",
                        ContextCompat.getColor(this, R.color.card_memory), MemoryGameActivity.class),
                new MenuItem("🚒", "장난감 구조대", "블록 친구들을 바구니로!",
                        ContextCompat.getColor(this, R.color.card_cleanup), CleanupGameActivity.class)
        );
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_game_menu);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        MenuGrid.render(this, findViewById(R.id.game_grid), games(), COLUMNS);
    }
}
