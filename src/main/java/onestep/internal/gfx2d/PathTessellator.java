package onestep.internal.gfx2d;

/** Ear-clipping triangulator for simple 2D polygons; reuses its index buffer. */
public final class PathTessellator {
    private int[] indices = new int[256];
    private int[] ring = new int[256];
    private int count;

    /** Allocation-free triangulation; read the result with {@link #indices()}. */
    public int triangulateReuse(float[] xy, int pointCount) {
        count = Math.max(0, Math.min(pointCount, ring.length));
        if (count < 3) return 0;
        for (int i=0;i<count;i++) ring[i]=i;
        int trips=0, out=0;
        while (count>3 && trips<ring.length*ring.length) {
            boolean clipped=false;
            for (int i=0;i<count;i++) {
                int a=ring[(i+count-1)%count], b=ring[i], c=ring[(i+1)%count];
                if (!convex(xy,a,b,c) || containsPoint(xy,a,b,c,count,i)) continue;
                ensure(out+3);
                indices[out++]=a; indices[out++]=b; indices[out++]=c;
                System.arraycopy(ring,i+1,ring,i,count-i-1);
                count--; clipped=true; break;
            }
            if (!clipped) break;
            trips++;
        }
        if (count==3) {
            ensure(out+3);
            indices[out++]=ring[0]; indices[out++]=ring[1]; indices[out++]=ring[2];
        }
        return out;
    }

    /** Compatibility helper; copies the reusable indices because callers may retain them. */
    public int[] triangulate(float[] xy, int pointCount) {
        int n = triangulateReuse(xy, pointCount);
        return java.util.Arrays.copyOf(indices, n);
    }

    /** Internal index buffer, valid until the next triangulation. */
    public int[] indices(){ return indices; }

    private static boolean convex(float[] p,int a,int b,int c){
        float cross=(p[b*2]-p[a*2])*(p[c*2+1]-p[b*2+1])
                -(p[b*2+1]-p[a*2+1])*(p[c*2]-p[b*2]);
        return cross>1e-6f;
    }

    private boolean containsPoint(float[] p,int a,int b,int c,int n,int skip){
        for (int i=0;i<n;i++) {
            if (i==skip || i==(skip+1)%n || i==(skip+n-1)%n) continue;
            int q=ring[i];
            if (pointInTriangle(p,q,a,b,c)) return true;
        }
        return false;
    }

    private static boolean pointInTriangle(float[] p,int q,int a,int b,int c){
        float ax=p[a*2],ay=p[a*2+1],bx=p[b*2],by=p[b*2+1],cx=p[c*2],cy=p[c*2+1];
        float px=p[q*2],py=p[q*2+1];
        float d1=(px-bx)*(ay-by)-(ax-bx)*(py-by);
        float d2=(px-cx)*(by-cy)-(bx-cx)*(py-cy);
        float d3=(px-ax)*(cy-ay)-(cx-ax)*(py-cy);
        return (d1>=0&&d2>=0&&d3>=0)||(d1<=0&&d2<=0&&d3<=0);
    }

    private void ensure(int n){
        if (n<=indices.length) return;
        indices=java.util.Arrays.copyOf(indices,Math.max(n,indices.length*2));
    }
}
