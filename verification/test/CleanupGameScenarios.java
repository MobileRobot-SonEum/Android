import com.damum.daycaretemi.cleanup.CleanupGameEngine;
import com.damum.daycaretemi.cleanup.FloorDifferenceAnalyzer;
import com.damum.daycaretemi.cleanup.CleanupAreaConfig;
import java.util.*;

public final class CleanupGameScenarios {
    static void ok(boolean b, String msg) { if (!b) throw new AssertionError(msg); }
    static byte[] frame(int width, int height, boolean clutter) {
        byte[] f = new byte[width*height*3/2];
        Arrays.fill(f,0,width*height,(byte)120);
        for (int i=width*height; i<f.length;i+=2) { f[i]=(byte)128;f[i+1]=(byte)128; }
        if (clutter) {
            for(int y=35;y<90;y++)for(int x=45;x<115;x++) f[y*width+x]=(byte)60;
            for(int y=34;y<90;y+=2)for(int x=44;x<116;x+=2) {
                int uv=width*height+(y/2)*width+x;
                f[uv]=(byte)210;f[uv+1]=(byte)100;
            }
        }
        return f;
    }
    public static void main(String[] args) {
        ok(CleanupAreaConfig.ROOM_WIDTH_METERS==10f,"room width");
        ok(CleanupAreaConfig.ROOM_LENGTH_METERS==10f,"room length");
        ok(CleanupAreaConfig.FLOOR_ZONE_WIDTH_METERS<CleanupAreaConfig.ROOM_WIDTH_METERS,"local scan");
        CleanupGameEngine game=new CleanupGameEngine();
        ok(!game.setEmptyReference(.6f),"weak floor ref");
        ok(game.setEmptyReference(1f),"clean floor ref");
        ok(!game.setToysReference(.97f),"insufficient clutter");
        ok(game.setToysReference(.55f),"clutter capture");
        ok(game.evaluate(-1f)==CleanupGameEngine.Verdict.INVALID,"invalid camera");
        ok(game.evaluate(.68f)==CleanupGameEngine.Verdict.INCOMPLETE,"still cluttered");
        ok(game.getAttempts()==1,"one attempt");
        ok(game.evaluate(.85f)==CleanupGameEngine.Verdict.COMPLETE,"loose success 60%+ ");
        ok(game.getLastProgress()==67,"progress displayed as estimate");
        game.againWithSameCameraPosition();
        ok(game.getStage()==CleanupGameEngine.Stage.TOYS_REFERENCE,"again keeps ref");
        game.restartCalibration();
        ok(game.getStage()==CleanupGameEngine.Stage.EMPTY_REFERENCE,"calibration reset");
        game.startManualMode();
        ok(game.isManualMode(),"manual mode");
        ok(game.evaluate(.9f)==CleanupGameEngine.Verdict.INVALID,"manual no score");
        ok(game.finishManually(),"manual done");
        ok(game.getLastProgress()==-1,"no fake manual score");
        FloorDifferenceAnalyzer.Frame clean = FloorDifferenceAnalyzer.fromNv21(frame(160,120,false),160,120);
        FloorDifferenceAnalyzer.Frame toys = FloorDifferenceAnalyzer.fromNv21(frame(160,120,true),160,120);
        ok(clean!=null && toys!=null,"camera preview parsing");
        ok(FloorDifferenceAnalyzer.fromNv21(new byte[10],160,120)==null,"reject invalid data");
        ok(FloorDifferenceAnalyzer.reference(Arrays.asList(clean,clean,clean,clean))!=null,"stable reference");
        ok(FloorDifferenceAnalyzer.visibleFloorFraction(clean,clean)>.99f,"clean floor 100% ");
        float covered=FloorDifferenceAnalyzer.visibleFloorFraction(clean,toys);
        ok(covered<.88f && covered>.3f,"block toys detected: "+covered);
        ok(FloorDifferenceAnalyzer.reference(Arrays.asList(clean,clean,toys,toys))==null,"moving baseline rejected");
        System.out.println("PASS gray-floor approximate analyzer, game progression, manual fallback");
    }
}
