package dev.unidroid.controls;
import org.junit.Test;
import static org.junit.Assert.*;
public class ControlBridgeTest {
    @Test public void shortPressDuringStallSurvivesOnePollThenReleases() {
        ControlBridge.reset(); ControlBridge.key(66,true); ControlBridge.key(66,false);
        assertEquals(1,ControlBridge.poll()[73]); assertEquals(0,ControlBridge.poll()[73]);
    }
    @Test public void diagonalsMouseAndScrollStayIndependentAndCancelCleanly() {
        ControlBridge.reset(); ControlBridge.key(19,true); ControlBridge.key(22,true); ControlBridge.key(1002,true);
        ControlBridge.pointer(.2f,.8f); ControlBridge.scroll(-1); int[] state=ControlBridge.poll();
        assertEquals(1,state[26]); assertEquals(1,state[29]); assertEquals(2,state[1]); assertEquals(200000,state[2]); assertEquals(800000,state[3]); assertEquals(-1,state[4]);
        ControlBridge.key(22,false); state=ControlBridge.poll(); assertEquals(1,state[26]); assertEquals(0,state[29]); assertEquals(0,state[4]);
        ControlBridge.reset(); for(int value:java.util.Arrays.copyOfRange(ControlBridge.poll(),7,296)) assertEquals(0,value);
        assertEquals(0,ControlBridge.poll()[1]);
    }
    @Test public void frameLimitIsOptInAndSurvivesLayoutRoundTrip() throws Exception {
        ControlLayout layout=ControlLayout.defaults(true); assertEquals(0,layout.frameLimit);
        layout.frameLimit=60; assertEquals(60,ControlLayout.decode(layout.encode()).frameLimit);
        ControlBridge.limit(60); assertEquals(60,ControlBridge.poll()[5]); ControlBridge.limit(0); assertEquals(0,ControlBridge.poll()[5]);
    }
    @Test public void performanceOptionsPreservePacketSizeAndKeyOffsets() {
        ControlBridge.reset(); ControlBridge.settings(30,75,1); ControlBridge.key(66,true);
        int[] state=ControlBridge.poll();
        assertEquals(296,state.length); assertEquals(1,state[0]); assertEquals(30,state[5]);
        assertEquals(75,state[6]); assertEquals(1,state[7]); assertEquals(1,state[73]);
        ControlBridge.reset(); state=ControlBridge.poll(); assertEquals(0,state[73]); assertEquals(30,state[5]);
        ControlBridge.settings(999,13,9); state=ControlBridge.poll();
        assertEquals(0,state[5]); assertEquals(100,state[6]); assertEquals(0,state[7]);
        ControlBridge.settings(0,100,0);
    }
}
