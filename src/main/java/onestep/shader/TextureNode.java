package onestep.shader;

import onestep.assets.Texture;
import onestep.core.GameException;

/**
 * A sampler parameter node with convenient sampling operations.
 *
 * <p>The M5 renderer does not expose a texture descriptor yet, so samples from a texture
 * <em>parameter</em> are emitted as documented {@code vec4(0.0)} stubs and reported as a WARNING
 * by {@link ShaderBuilder#validate()}. The node graph and its VEC4 result type are still valid,
 * which lets node-library helpers such as {@code Nodes.unpackNormal(Node)} consume the result.</p>
 */
public final class TextureNode extends Param {
    private final Texture texture;

    TextureNode(ShaderBuilder builder, String key, Texture texture, String location) {
        super(builder, Type.SAMPLER2D, key, texture, location);
        this.texture = texture;
    }

    public Texture texture() { return texture; }

    public Node sample(Node uv) { return sampleImpl("texture", new Node[]{this, uv}, uv); }

    public Node sample(float u, float v) { return sample(builder().v2(u, v)); }

    public Node sampleLod(Node uv, Node lod) {
        requireUv(uv);
        if (lod.type() != Type.FLOAT) throw new GameException("sampleLod requires a FLOAT lod but got "
                + lod.type() + " created at " + lod.javaLocation());
        return builder().make(Op.TEX_SAMPLE, Type.VEC4, new Node[]{this, uv, lod},
                "textureLod", null, 0, lod.javaLocation());
    }

    public Node sampleLod(Node uv, float lod) { return sampleLod(uv, builder().f(lod)); }

    public Node sampleBias(Node uv, float bias) {
        requireUv(uv);
        return builder().make(Op.TEX_SAMPLE, Type.VEC4, new Node[]{this, uv, builder().f(bias)},
                "textureBias", null, 0, uv.javaLocation());
    }

    public Node sampleGrad(Node uv, Node dPdx, Node dPdy) {
        requireUv(uv);
        return builder().make(Op.TEX_SAMPLE, Type.VEC4, new Node[]{this, uv, dPdx, dPdy},
                "textureGrad", null, 0, dPdy.javaLocation());
    }

    /** Texture size is emitted as a raw call; the renderer stub reports a zero-sized image. */
    public Node size() {
        return builder().rawCall("textureSize", Type.VEC2, this);
    }

    private Node sampleImpl(String function, Node[] args, Node locationSource) {
        requireUv(args[1]);
        return builder().make(Op.TEX_SAMPLE, Type.VEC4, args,
                "texture".equals(function) ? null : function, null, 0, locationSource.javaLocation());
    }

    private static void requireUv(Node uv) {
        if (uv.type() != Type.VEC2) {
            throw new GameException("Shader operation 'sample' requires a VEC2 uv but got "
                    + uv.type() + " created at " + uv.javaLocation());
        }
    }
}
