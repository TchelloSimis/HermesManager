package br.com.tchello.pace;

/** Distances are in pixels; velocity and fling threshold are in px/s. */
final class DockMotion {
    private DockMotion() {}

    // Undecided / horizontal / child. The caller locks the first decision until UP.
    static int axis(float dx,float dy,int slop){
        float x=Math.abs(dx),y=Math.abs(dy);
        if(Math.max(x,y)<=slop)return 0;
        return x>1.5f*y ? 1 : -1;
    }
    static float clamp(float page){return Math.max(0,Math.min(3,page));}
    static float dock(float x,float slot){return clamp(x/slot-.5f);}

    static int target(float origin,float dx,int width,float vx,int minTravel,int minSpeed){
        // StudyApp's .30 pager threshold; STT's short-fling floor and direction guard.
        // A spring can be grabbed between pages. Don't jump another page on a tiny grab.
        int start=Math.round(origin);
        boolean fling=Math.abs(dx)>=minTravel && Math.abs(vx)>=minSpeed && vx*dx>0;
        float position=clamp(origin-dx/width),travel=position-start;
        if((Math.abs(dx)/width>=.30f || fling) && travel*dx<0)
            return Math.round(clamp(start+Math.signum(travel)));
        return Math.round(position);
    }

    // Unit-mass underdamped step response, stopped at first contact with the target.
    static float spring(float seconds,int stiffness,float damping){
        double u=seconds*Math.sqrt(stiffness),w=Math.sqrt(1-damping*damping);
        return (float)Math.min(1,1-Math.exp(-damping*u)*(Math.cos(w*u)+damping/w*Math.sin(w*u)));
    }
    static float ease(float t){float u=Math.max(0,Math.min(1,t));return u*u*(3-2*u);}
    static float turn(float t){return 60*(.91f*ease(t/.76f)+.09f*ease((t-.76f)/.24f));}
}
