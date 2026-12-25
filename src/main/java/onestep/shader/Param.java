package onestep.shader;

/**
 * A shader parameter: a Node that also carries the material schema entry for its default
 * value, display label and optional UI range.
 */
public class Param extends Node {
    private String paramKey;
    private String label;
    private float rangeMin;
    private float rangeMax;
    private boolean hasRange;
    private Object defaultValue;

    protected Param(ShaderBuilder builder, Type type, String key, Object defaultValue, String location) {
        super(builder, new Expr(Op.PARAM, null, key, null, 0), type, key, location);
        this.paramKey = key;
        this.defaultValue = defaultValue;
        this.label = key;
        builder.register(this);
        builder.addParam(this);
    }

    /** Schema key used by Material/Shader parameter maps. */
    public String paramKey() { return paramKey; }
    public Object defaultValue() { return defaultValue; }
    public String label() { return label; }
    public float rangeMin() { return rangeMin; }
    public float rangeMax() { return rangeMax; }
    public boolean hasRange() { return hasRange; }

    public Param range(float min, float max) {
        this.rangeMin = min;
        this.rangeMax = max;
        this.hasRange = true;
        return this;
    }

    public Param label(String value) {
        this.label = value == null ? "" : value;
        return this;
    }

    /** Renames the schema key; the node keeps its structural identity. */
    public Param name(String value) {
        builder().renameParam(this, value);
        return this;
    }

    void setParamKey(String value) { this.paramKey = value; }
    void setDefaultValue(Object value) { this.defaultValue = value; }
}
