package onestep.core;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Log {
    public enum Level { INFO, WARN, ERROR }
    private static Level min = Level.INFO;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    public static void setLevel(Level l){ min=l; }
    private static void out(Level l, String msg, Throwable t){
        if (l.ordinal() < min.ordinal()) return;
        String ts = LocalTime.now().format(TIME_FORMAT);
        System.out.println("[" + ts + "] " + l + " " + msg);
        if (t != null) t.printStackTrace();
    }
    public static void info(String fmt, Object... args){ out(Level.INFO, format(fmt,args), null); }
    public static void warn(String fmt, Object... args){ out(Level.WARN, format(fmt,args), null); }
    public static void error(String fmt, Object... args){
        if (args.length>0 && args[args.length-1] instanceof Throwable) {
            Throwable t = (Throwable) args[args.length-1];
            Object[] a = new Object[args.length-1];
            System.arraycopy(args,0,a,0,a.length);
            out(Level.ERROR, format(fmt,a), t);
        } else out(Level.ERROR, format(fmt,args), null);
    }
    private static final Pattern SPEC = Pattern.compile("%[-+0-9.#]*[sdfi]");

    private static String format(String fmt, Object... args){
        if (args.length == 0) return fmt;
        StringBuffer out = new StringBuffer();
        Matcher m = SPEC.matcher(fmt);
        int i = 0;
        while (m.find() && i < args.length) {
            String token = m.group();
            Object arg = args[i++];
            // Java's Formatter has no %i; the old logger accepted it as an integer.
            if (token.endsWith("i")) token = token.substring(0, token.length() - 1) + "d";
            String value;
            try { value = String.format(token, arg); }
            catch (RuntimeException e) { value = String.valueOf(arg); }
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }
}