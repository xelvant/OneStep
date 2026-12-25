package onestep.math;

public final class Easing {
    public static float linear(float t){ return t; }
    public static float inQuad(float t){ return t*t; }
    public static float outQuad(float t){ return 1-(1-t)*(1-t); }
    public static float inOutQuad(float t){ return t<0.5f?2*t*t:1-(float)Math.pow(-2*t+2,2)/2; }
    public static float inCubic(float t){ return t*t*t; }
    public static float outCubic(float t){ return 1-(float)Math.pow(1-t,3); }
    public static float inOutCubic(float t){ return t<0.5f?4*t*t*t:1-(float)Math.pow(-2*t+2,3)/2; }
    public static float inQuart(float t){ return t*t*t*t; }
    public static float outQuart(float t){ return 1-(float)Math.pow(1-t,4); }
    public static float inOutQuart(float t){ return t<0.5f?8*t*t*t*t:1-(float)Math.pow(-2*t+2,4)/2; }
    public static float inQuint(float t){ return (float)Math.pow(t,5); }
    public static float outQuint(float t){ return 1-(float)Math.pow(1-t,5); }
    public static float inOutQuint(float t){ return t<0.5f?16*(float)Math.pow(t,5):1-(float)Math.pow(-2*t+2,5)/2; }
    public static float inSine(float t){ return 1-(float)Math.cos(t*Math.PI/2); }
    public static float outSine(float t){ return (float)Math.sin(t*Math.PI/2); }
    public static float inOutSine(float t){ return ((float)Math.cos(Math.PI*t)-1)/-2; }
    public static float inExpo(float t){ return t==0?0:(float)Math.pow(2,10*t-10); }
    public static float outExpo(float t){ return t==1?1:1-(float)Math.pow(2,-10*t); }
    public static float inOutExpo(float t){
        if(t==0) return 0; if(t==1) return 1;
        return t<0.5f?(float)Math.pow(2,20*t-10)/2:(2-(float)Math.pow(2,-20*t+10))/2;
    }
    public static float inCirc(float t){ return 1-(float)Math.sqrt(1-t*t); }
    public static float outCirc(float t){ return (float)Math.sqrt(1-(t-1)*(t-1)); }
    public static float inOutCirc(float t){
        return t<0.5f?(1-(float)Math.sqrt(1-4*t*t))/2:((float)Math.sqrt(1-(-2*t+2)*(-2*t+2))+1)/2;
    }
    public static float outBounce(float t){
        if(t<1/2.75f) return 7.5625f*t*t;
        if(t<2/2.75f){ t-=1.5f/2.75f; return 7.5625f*t*t+0.75f; }
        if(t<2.5/2.75f){ t-=2.25f/2.75f; return 7.5625f*t*t+0.9375f; }
        t-=2.625f/2.75f; return 7.5625f*t*t+0.984375f;
    }
    public static float inBounce(float t){ return 1-outBounce(1-t); }
    public static float inOutBounce(float t){ return t<0.5f?inBounce(t*2)/2:outBounce(t*2-1)/2+0.5f; }
    public static float outElastic(float t){
        if(t==0||t==1) return t;
        return (float)Math.pow(2,-10*t)* (float)Math.sin((t-0.075f)*(2*Math.PI)/0.3f)+1;
    }
    public static float inElastic(float t){
        if(t==0||t==1) return t;
        return -(float)Math.pow(2,10*t-10)*(float)Math.sin((t-0.075f)*(2*Math.PI)/0.3f);
    }
    public static float inBack(float t){ float c=1.70158f; return (c+1)*t*t*t - c*t*t; }
    public static float outBack(float t){ float c=1.70158f; return 1+(c+1)*(float)Math.pow(t-1,3)+c*(float)Math.pow(t-1,2); }
    public static float inOutBack(float t){
        float c=1.70158f*1.525f;
        return t<0.5f?((float)Math.pow(2*t,2)*((c+1)*2*t-c))/2:( (float)Math.pow(2*t-2,2)*((c+1)*(2*t-2)+c)+2)/2;
    }
    public static float customCubicBezier(float x1,float y1,float x2,float y2,float t){
        // approximate
        return t;
    }
    public static float custom(float x1,float y1,float x2,float y2,float t){ return customCubicBezier(x1,y1,x2,y2,t); }
    public static float cubicBezier(float x1,float y1,float x2,float y2,float t){ return customCubicBezier(x1,y1,x2,y2,t); }
}