package core;

import java.util.ArrayList;

public class MeshFactory {

    // Vertex layout: pos3, uv2, normal3, tangent3, material = 12 floats

    public static Mesh createBlock() {
        return createBox(1f, 1f, 1f);
    }

    public static Mesh createSlab() {
        return createBox(1f, 0.5f, 1f, 0f, -0.25f, 0f);
    }

    public static Mesh createBox(float sx, float sy, float sz) {
        return createBox(sx, sy, sz, 0f, 0f, 0f);
    }

    public static Mesh createBox(float sx, float sy, float sz, float ox, float oy, float oz) {
        Mesh m = new Mesh();
        m.name = "box";
        float hx = sx / 2f, hy = sy / 2f, hz = sz / 2f;
        float minX = -hx + ox, maxX = hx + ox;
        float minY = -hy + oy, maxY = hy + oy;
        float minZ = -hz + oz, maxZ = hz + oz;

        ArrayList<Float> V = new ArrayList<>();
        ArrayList<Integer> I = new ArrayList<>();
        // faces: +X, -X, +Y, -Y, +Z, -Z with normals and tangents
        // +X: normal (1,0,0), tangent (0,0,1)
        addFace(V, I, 0,
            new float[]{maxX,minY,minZ}, new float[]{maxX,minY,maxZ}, new float[]{maxX,maxY,maxZ}, new float[]{maxX,maxY,minZ},
            new float[]{1,0,0}, new float[]{0,0,1});
        // -X
        addFace(V, I, 1,
            new float[]{minX,minY,maxZ}, new float[]{minX,minY,minZ}, new float[]{minX,maxY,minZ}, new float[]{minX,maxY,maxZ},
            new float[]{-1,0,0}, new float[]{0,0,-1});
        // +Y
        addFace(V, I, 2,
            new float[]{minX,maxY,minZ}, new float[]{maxX,maxY,minZ}, new float[]{maxX,maxY,maxZ}, new float[]{minX,maxY,maxZ},
            new float[]{0,1,0}, new float[]{1,0,0});
        // -Y
        addFace(V, I, 3,
            new float[]{minX,minY,maxZ}, new float[]{maxX,minY,maxZ}, new float[]{maxX,minY,minZ}, new float[]{minX,minY,minZ},
            new float[]{0,-1,0}, new float[]{1,0,0});
        // +Z
        addFace(V, I, 4,
            new float[]{minX,minY,maxZ}, new float[]{maxX,minY,maxZ}, new float[]{maxX,maxY,maxZ}, new float[]{minX,maxY,maxZ},
            new float[]{0,0,1}, new float[]{1,0,0});
        // -Z
        addFace(V, I, 5,
            new float[]{maxX,minY,minZ}, new float[]{minX,minY,minZ}, new float[]{minX,maxY,minZ}, new float[]{maxX,maxY,minZ},
            new float[]{0,0,-1}, new float[]{-1,0,0});

        m.vertices = toFloatArray(V);
        m.indices = toIntArray(I);
        for (int i = 0; i < 6; i++) {
            m.faceIndexStart[i] = i * 6;
            m.faceIndexCount[i] = 6;
        }
        return m;
    }

    private static void addFace(ArrayList<Float> V, ArrayList<Integer> I, int faceIdx,
                                 float[] p0, float[] p1, float[] p2, float[] p3,
                                 float[] n, float[] t) {
        int base = V.size() / 12;
        float[][] ps = {p0,p1,p2,p3};
        float[][] uvs = {{0,0},{1,0},{1,1},{0,1}};
        for (int i = 0; i < 4; i++) {
            V.add(ps[i][0]); V.add(ps[i][1]); V.add(ps[i][2]);
            V.add(uvs[i][0]); V.add(uvs[i][1]);
            V.add(n[0]); V.add(n[1]); V.add(n[2]);
            V.add(t[0]); V.add(t[1]); V.add(t[2]);
            V.add(0f); // material slot 0
        }
        I.add(base); I.add(base+1); I.add(base+2);
        I.add(base); I.add(base+2); I.add(base+3);
    }

    public static Mesh createSlope() {
        Mesh m = new Mesh();
        m.name = "slope";
        ArrayList<Float> V = new ArrayList<>();
        ArrayList<Integer> I = new ArrayList<>();
        float[][] verts = {
            {-0.5f, -0.5f, -0.5f},
            {0.5f, -0.5f, -0.5f},
            {-0.5f, -0.5f, 0.5f},
            {0.5f, -0.5f, 0.5f},
            {-0.5f, 0.5f, -0.5f},
            {0.5f, 0.5f, -0.5f},
        };
        // bottom
        addQuad(V, I, verts[0], verts[1], verts[3], verts[2],
            new float[]{0,-1,0}, new float[]{1,0,0});
        // back
        addQuad(V, I, verts[0], verts[1], verts[5], verts[4],
            new float[]{0,0,-1}, new float[]{-1,0,0});
        // left tri
        addTri(V, I, verts[0], verts[2], verts[4],
            new float[]{-1,0,0}, new float[]{0,0,1});
        // right tri
        addTri(V, I, verts[1], verts[5], verts[3],
            new float[]{1,0,0}, new float[]{0,0,-1});
        // slope
        addQuad(V, I, verts[4], verts[5], verts[3], verts[2],
            new float[]{0,0.707f,0.707f}, new float[]{1,0,0});
        m.vertices = toFloatArray(V);
        m.indices = toIntArray(I);
        return m;
    }

    public static Mesh createSphere() {
        Mesh m = new Mesh();
        m.name = "sphere";
        ArrayList<Float> V = new ArrayList<>();
        ArrayList<Integer> I = new ArrayList<>();
        int stacks = 16, slices = 16;
        for (int i = 0; i <= stacks; i++) {
            double phi = Math.PI * i / stacks;
            for (int j = 0; j <= slices; j++) {
                double theta = 2 * Math.PI * j / slices;
                float x = (float)(Math.sin(phi) * Math.cos(theta)) * 0.5f;
                float y = (float)(Math.cos(phi)) * 0.5f;
                float z = (float)(Math.sin(phi) * Math.sin(theta)) * 0.5f;
                float u = (float) j / slices;
                float v = (float) i / stacks;
                // normal = position normalized (sphere centered at origin)
                float len = (float)Math.sqrt(x*x+y*y+z*z);
                float nx = (len>0)? x/len : 0;
                float ny = (len>0)? y/len : 1;
                float nz = (len>0)? z/len : 0;
                // tangent
                float tx = (float)(-Math.sin(theta));
                float ty = 0;
                float tz = (float)(Math.cos(theta));
                V.add(x); V.add(y); V.add(z);
                V.add(u); V.add(v);
                V.add(nx); V.add(ny); V.add(nz);
                V.add(tx); V.add(ty); V.add(tz);
                V.add(0f); // material slot 0
            }
        }
        for (int i = 0; i < stacks; i++) {
            for (int j = 0; j < slices; j++) {
                int a = i * (slices + 1) + j;
                int b = a + slices + 1;
                I.add(a); I.add(b); I.add(a + 1);
                I.add(a + 1); I.add(b); I.add(b + 1);
            }
        }
        m.vertices = toFloatArray(V);
        m.indices = toIntArray(I);
        return m;
    }

    private static void addQuad(ArrayList<Float> V, ArrayList<Integer> I,
                                 float[] p0, float[] p1, float[] p2, float[] p3,
                                 float[] n, float[] t) {
        int base = V.size() / 12;
        float[][] ps = {p0,p1,p2,p3};
        float[][] us = {{0,0},{1,0},{1,1},{0,1}};
        for (int i = 0; i < 4; i++) {
            V.add(ps[i][0]); V.add(ps[i][1]); V.add(ps[i][2]);
            V.add(us[i][0]); V.add(us[i][1]);
            V.add(n[0]); V.add(n[1]); V.add(n[2]);
            V.add(t[0]); V.add(t[1]); V.add(t[2]);
            V.add(0f); // material slot 0
        }
        I.add(base); I.add(base+1); I.add(base+2);
        I.add(base); I.add(base+2); I.add(base+3);
    }

    private static void addTri(ArrayList<Float> V, ArrayList<Integer> I,
                                float[] p0, float[] p1, float[] p2,
                                float[] n, float[] t) {
        int base = V.size() / 12;
        float[][] ps = {p0,p1,p2};
        float[][] us = {{0,0},{1,0},{0,1}};
        for (int i = 0; i < 3; i++) {
            V.add(ps[i][0]); V.add(ps[i][1]); V.add(ps[i][2]);
            V.add(us[i][0]); V.add(us[i][1]);
            V.add(n[0]); V.add(n[1]); V.add(n[2]);
            V.add(t[0]); V.add(t[1]); V.add(t[2]);
            V.add(0f); // material slot 0
        }
        I.add(base); I.add(base+1); I.add(base+2);
    }

    private static float[] toFloatArray(ArrayList<Float> list) {
        float[] arr = new float[list.size()];
        for (int i = 0; i < list.size(); i++) arr[i] = list.get(i);
        return arr;
    }

    private static int[] toIntArray(ArrayList<Integer> list) {
        int[] arr = new int[list.size()];
        for (int i = 0; i < list.size(); i++) arr[i] = list.get(i);
        return arr;
    }
}