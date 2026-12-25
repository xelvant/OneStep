package onestep.math;

/** Local transform composed as translation * rotation * scale, optionally under a parent. */
public class Transform {
    public Vec3 position = new Vec3();
    public Quat rotation = new Quat();
    public Vec3 scale = new Vec3(1,1,1);
    public Transform parent;

    private final Mat4 scratch = new Mat4();

    public Mat4 matrix(){
        Mat4 m = composeLocal(new Mat4());
        if (parent != null) m = parent.matrix().mul(m);
        return m;
    }

    public Mat4 matrix(Mat4 out){
        composeLocal(out);
        if (parent != null) parent.matrix().mul(out, out);
        return out;
    }

    private Mat4 composeLocal(Mat4 out){
        return Mat4.compose(position, rotation, scale, out);
    }

    /** Forward is the quaternion's local +Z axis; scale never affects the direction. */
    public Vec3 forward(){ return forward(new Vec3()); }
    public Vec3 forward(Vec3 out){ return axis(2, out); }

    public Vec3 right(){ return right(new Vec3()); }
    public Vec3 right(Vec3 out){ return axis(0, out); }

    public Vec3 up(){ return up(new Vec3()); }
    public Vec3 up(Vec3 out){ return axis(1, out); }

    private Vec3 axis(int column, Vec3 out){
        rotation.toMat4(scratch);
        out.set(scratch.m[column*4], scratch.m[column*4+1], scratch.m[column*4+2]);
        float len=(float)Math.sqrt(out.x*out.x+out.y*out.y+out.z*out.z);
        if (len>1e-8f) { out.x/=len; out.y/=len; out.z/=len; }
        return out;
    }

    /** Points local +Z at {@code target} while leaving scale untouched. */
    public void lookAt(Vec3 target){ lookAt(target, new Vec3(0f,1f,0f)); }

    public void lookAt(Vec3 target, Vec3 up){
        float dx=target.x-position.x, dy=target.y-position.y, dz=target.z-position.z;
        if (dx*dx+dy*dy+dz*dz<1e-12f) return;
        Quat.lookRotation(dx, dy, dz, up, rotation);
    }
}
