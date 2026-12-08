import com.damum.daycaretemi.cleanup.CleanupGameEngine;
import com.damum.daycaretemi.cleanup.FloorAnomalyAnalyzer;
import com.damum.daycaretemi.cleanup.CleanupAreaConfig;
import java.util.*;

public final class CleanupGameScenarios {
    static void ok(boolean b, String msg) { if (!b) throw new AssertionError(msg); }
    static byte[] floor(int width, int height, int toyCoverage, boolean sameGray) {
        byte[] f = new byte[width * height * 3 / 2];
        Arrays.fill(f, 0, width * height, (byte) 120);
        for (int i = width * height; i < f.length; i += 2) { f[i]=(byte)128; f[i+1]=(byte)128; }
        // 카메라 ROI 중앙에 놓인 물체를 흉내낸다. 'toyCoverage'는 0~100.
        int x0 = 40, x1 = 120, y0 = 35, y1 = 85;
        int until = y0 + (y1-y0) * toyCoverage / 100;
        for (int y=y0;y<until;y++) for(int x=x0;x<x1;x++) f[y*width+x]=(byte)(sameGray ? 60 : 75);
        if (!sameGray) for (int y=y0; y<until; y+=2) for(int x=x0; x<x1; x+=2) {
            int uv=width*height+(y/2)*width+x;
            f[uv]=(byte)210;f[uv+1]=(byte)100;
        }
        return f;
    }
    static FloorAnomalyAnalyzer.Frame decode(byte[] data) {
        return FloorAnomalyAnalyzer.fromNv21(data,160,120);
    }
    public static void main(String[] args) {
        ok(CleanupAreaConfig.ROOM_WIDTH_METERS==10f,"room width");
        CleanupGameEngine game=new CleanupGameEngine();
        ok(game.getStage()==CleanupGameEngine.Stage.READY,"no baseline needed");
        ok(game.evaluate(.95f)==CleanupGameEngine.Verdict.INVALID,"must start");
        ok(game.begin(),"start");
        ok(game.evaluate(-1f)==CleanupGameEngine.Verdict.INVALID,"invalid camera");
        ok(game.evaluate(.40f)==CleanupGameEngine.Verdict.INCOMPLETE,"still cluttered");
        ok(game.getAttempts()==1,"first check");
        ok(game.evaluate(.83f)==CleanupGameEngine.Verdict.COMPLETE,"loose result");
        ok(game.getLastFloorVisiblePercent()==83,"visible-floor score");
        game.restart();
        ok(game.begin(),"replay");
        game.startManualMode();
        ok(game.isManualMode(),"manual flag");
        ok(game.evaluate(.99f)==CleanupGameEngine.Verdict.INVALID,"manual doesn't fake score");
        ok(game.finishManually(),"manual done");
        ok(game.getLastFloorVisiblePercent()==-1,"no fake manual score");

        FloorAnomalyAnalyzer.Frame clean=decode(floor(160,120,0,false));
        FloorAnomalyAnalyzer.Frame few=decode(floor(160,120,10,false));
        FloorAnomalyAnalyzer.Frame many=decode(floor(160,120,85,false));
        FloorAnomalyAnalyzer.Frame dark=decode(floor(160,120,85,true));
        ok(clean!=null && many!=null,"camera preview parsing");
        ok(FloorAnomalyAnalyzer.fromNv21(new byte[10],160,120)==null,"bad NV21 rejected");
        float a=FloorAnomalyAnalyzer.visibleFloorFraction(clean);
        float b=FloorAnomalyAnalyzer.visibleFloorFraction(few);
        float c=FloorAnomalyAnalyzer.visibleFloorFraction(many);
        float d=FloorAnomalyAnalyzer.visibleFloorFraction(dark);
        System.out.println("floor visibility clean="+a+" few="+b+" many="+c+" dark="+d);
        ok(a>.98f,"clean floor mostly visible");
        ok(b>a-.13f,"some blocks small occupied area");
        ok(c>=0f && c<b-.1f,"toy piles lower visible area");
        ok(d>=0f && d<a-.1f,"dark grey toy also detected");
        ok(FloorAnomalyAnalyzer.stableVisibleFloorFraction(Arrays.asList(clean,clean,clean,clean))>.98f,"stable frames");
        ok(FloorAnomalyAnalyzer.stableVisibleFloorFraction(Arrays.asList(clean,many,clean,many))<0f,"moving scene rejected");
        System.out.println("PASS single-shot gray-floor anomaly scanner & game behavior");
    }
}
