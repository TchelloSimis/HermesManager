package br.com.tchello.pace;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import static br.com.tchello.pace.DockMotion.ease;

/** WatchSetter DockParts / e-Disciplinas DockMotion, on Pace's own 960-unit symbols.
 * The actual VectorDrawable paints BOTH endpoints. No background colour is sampled:
 * the disc is still travelling when the cutouts start to move. */
final class DockGlyph {
    static final int[] DURATION={620,570,510,390};
    private final Path frame=new Path(),dial=new Path(),hand=new Path();
    private final Matrix pivot=new Matrix();

    DockGlyph(int index){
        if(index!=0)return;
        // ic_speed.xml, Material Symbols Rounded (Apache 2.0). Expand q/t and apply
        // the group's translateY=960 once. Preserve the actual negative-space needle.
        hand.moveTo(418,620);hand.quadTo(443,645,481,643.5f);hand.quadTo(519,642,536,616);
        hand.lineTo(705,363);hand.quadTo(714,349,702.5f,337.5f);hand.quadTo(691,326,677,335);
        hand.lineTo(424,504);hand.quadTo(398,522,395.5f,558.5f);hand.quadTo(393,595,418,620);hand.close();
        dial.moveTo(204,800);dial.quadTo(182,800,163.5f,790.5f);dial.quadTo(145,781,134,762);
        dial.quadTo(108,715,94,664.5f);dial.quadTo(80,614,80,560);
        dial.quadTo(80,477,111.5f,404);dial.quadTo(143,331,197,277);
        dial.quadTo(251,223,324,191.5f);dial.quadTo(397,160,480,160);
        dial.quadTo(562,160,634,191);dial.quadTo(706,222,760,275.5f);
        dial.quadTo(814,329,846,400.5f);dial.quadTo(878,472,879,554);
        dial.quadTo(880,609,866.5f,661.5f);dial.quadTo(853,714,825,762);
        dial.quadTo(814,781,795.5f,790.5f);dial.quadTo(777,800,755,800);dial.close();
    }

    void draw(Canvas c,int index,Drawable original,Paint ink,float side,float t){
        int px=Math.round(side);
        original.setBounds(0,0,px,px);
        c.translate(-side/2,-side/2);
        if(t<=0 || t>=1 || index==3){
            c.scale(side/px,side/px);
            if(t<=0 || t>=1){original.draw(c);return;}
            // The square lies entirely in the solid annulus, outside the slightly
            // off-centre bore. Rotate only the six teeth, never the bore or hit box.
            float lo=px*.31f,hi=px*.69f;
            c.save();c.clipOutRect(lo,lo,hi,hi);c.rotate(DockMotion.turn(t),px/2f,px/2f);
            original.draw(c);c.restore();
            c.clipRect(lo,lo,hi,hi);original.draw(c);return;
        }
        c.scale(side/960,side/960);
        frame.rewind();frame.setFillType(Path.FillType.EVEN_ODD);
        if(index==0){
            // Sweep the gauge from the left stop back to its reading, with a short catch.
            float angle=-107*ease(t/.35f)+116*ease((t-.35f)/.46f)-9*ease((t-.81f)/.19f);
            pivot.setRotate(angle,480,560);frame.addPath(dial);frame.addPath(hand,pivot);
        }else if(index==1){
            // Resample from the baseline, then resolve to the original three heights.
            for(int i=0;i<3;i++){
                float u=t-.12f*i,beat=ease(u/.32f)-ease((u-.36f)/.40f);
                float x=160+240*i,top=i==0?360+275*beat:i==1?160+460*beat:520-360*beat;
                frame.addRoundRect(x,top,x+160,800,40,40,Path.Direction.CW);
            }
        }else{
            // Two staggered traffic lights scan their racks. Punch through the real
            // surface instead of painting fake holes in the colour of the final disc.
            for(int i=0;i<2;i++){
                float u=t-.18f*i,y=300+400*i;
                float travel=ease(u/.38f)-ease((u-.42f)/.40f);
                float x=300+360*travel,stretch=320*travel*(1-travel);
                frame.addRoundRect(120,y-180,840,y+180,40,40,Path.Direction.CW);
                frame.addRoundRect(x-60-stretch,y-60,x+60+stretch,y+60,60,60,Path.Direction.CW);
            }
        }
        c.drawPath(frame,ink);
    }
}
