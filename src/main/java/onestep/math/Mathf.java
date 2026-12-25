package onestep.math;

public final class Mathf {
    public static final float PI = (float)Math.PI;
    public static final float TAU = PI*2;
    public static final float DEG2RAD = PI/180f;
    public static final float RAD2DEG = 180f/PI;
    public static final float EPS = 1e-6f;

    public static float lerp(float a,float b,float t){ return a+(b-a)*t; }
    public static float inverseLerp(float a,float b,float v){ if(b-a==0) return 0; return (v-a)/(b-a); }
    public static float remap(float v,float inMin,float inMax,float outMin,float outMax){ return lerp(outMin,outMax,inverseLerp(inMin,inMax,v)); }
    public static float clamp(float v,float lo,float hi){ return Math.max(lo,Math.min(hi,v)); }
    public static float saturate(float v){ return clamp(v,0,1); }
    public static float smoothstep(float e0,float e1,float x){ float t=saturate((x-e0)/(e1-e0)); return t*t*(3-2*t); }
    public static float smootherstep(float e0,float e1,float x){ float t=saturate((x-e0)/(e1-e0)); return t*t*t*(t*(t*6-15)+10); }
    public static float wrap(float v,float max){ float r=v%max; if(r<0) r+=max; return r; }
    public static float pingPong(float t,float length){ float m=t%(length*2); return length - Math.abs(m-length); }
    public static float approach(float current,float target,float maxDelta){ if(current<target) return Math.min(current+maxDelta,target); return Math.max(current-maxDelta,target); }
    public static float damp(float current,float target,float lambda,float dt){ return lerp(current,target,1f-(float)Math.exp(-lambda*dt)); }
    public static float springDamp(float current,float target,float velocity,float omega,float zeta,float dt, float[] outVel){ 
        // simple critically damped
        float f = 1f + 2f*zeta*omega*dt + omega*omega*dt*dt;
        float oo = (current-target + (velocity + zeta*omega*(current-target))*dt) / f;
        float nv = velocity;
        if(outVel!=null && outVel.length>0) outVel[0]=nv;
        return target - oo;
    }
    public static float angleDiff(float a,float b){ float d=b-a; while(d>Math.PI) d-=2*Math.PI; while(d<-Math.PI) d+=2*Math.PI; return d; }
    public static float lerpAngle(float a,float b,float t){ return a + angleDiff(a,b)*t; }
    public static float moveTowards(float current,float target,float maxDelta){ return approach(current,target,maxDelta); }
    public static float sign(float v){ return v>0?1:(v<0?-1:0); }
    public static float snap(float v,float step){ return Math.round(v/step)*step; }
    public static boolean isNear(float a,float b,float eps){ return Math.abs(a-b)<=eps; }
}