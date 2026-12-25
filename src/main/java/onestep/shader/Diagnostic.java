package onestep.shader;

/** A validation message attached to a shader graph or one of its nodes. */
public final class Diagnostic {
    public enum Severity { ERROR, WARNING, INFO }

    private final Severity severity;
    private final String message;
    private final String nodeName;
    private final String javaLocation;

    public Diagnostic(Severity severity, String message, String nodeName, String javaLocation) {
        this.severity = severity == null ? Severity.INFO : severity;
        this.message = message == null ? "" : message;
        this.nodeName = nodeName == null ? "" : nodeName;
        this.javaLocation = javaLocation == null ? "" : javaLocation;
    }

    public Severity severity() { return severity; }
    public String message() { return message; }
    public String nodeName() { return nodeName; }
    public String javaLocation() { return javaLocation; }

    @Override
    public String toString() {
        return severity + ": " + message
                + (nodeName.isEmpty() ? "" : " [node " + nodeName + "]")
                + (javaLocation.isEmpty() ? "" : " (" + javaLocation + ")");
    }
}
