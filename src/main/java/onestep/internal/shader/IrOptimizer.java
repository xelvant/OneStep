package onestep.internal.shader;

import onestep.shader.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/** Reachability and deterministic ordering helpers shared by the emitter and graph stats. */
public final class IrOptimizer {
    private IrOptimizer() {}

    /** Dead-node elimination: everything reachable from the supplied output roots. */
    public static LinkedHashSet<Node> reachable(Collection<Node> roots) {
        LinkedHashSet<Node> out = new LinkedHashSet<>();
        Deque<Node> stack = new ArrayDeque<>();
        if (roots != null) for (Node r : roots) if (r != null) stack.push(r);
        while (!stack.isEmpty()) {
            Node n = stack.pop();
            if (!out.add(n)) continue;
            for (Node in : n.expr().in) if (in != null) stack.push(in);
        }
        return out;
    }

    /** Stable alphabetical order by structural key (never by creation order). */
    public static List<Node> sortedByKey(Collection<Node> nodes) {
        List<Node> out = new ArrayList<>(nodes);
        out.sort(Comparator.comparing(Node::structuralKey));
        return out;
    }

    /**
     * Kahn topological sort with a structural-key priority queue. Independent branches therefore
     * emit in the same order no matter which order the caller created them in.
     */
    public static List<Node> topological(Collection<Node> declared, Comparator<Node> priority) {
        Set<Node> set = new HashSet<>(declared);
        Map<Node, Integer> indegree = new HashMap<>();
        Map<Node, List<Node>> successors = new HashMap<>();
        for (Node n : set) {
            indegree.put(n, 0);
            successors.put(n, new ArrayList<>());
        }
        for (Node n : set) {
            for (Node in : n.expr().in) {
                if (set.contains(in)) {
                    indegree.merge(n, 1, Integer::sum);
                    successors.get(in).add(n);
                }
            }
        }
        PriorityQueue<Node> ready = new PriorityQueue<>(priority);
        for (Map.Entry<Node, Integer> e : indegree.entrySet()) {
            if (e.getValue() == 0) ready.add(e.getKey());
        }
        List<Node> out = new ArrayList<>(set.size());
        while (!ready.isEmpty()) {
            Node n = ready.poll();
            out.add(n);
            for (Node s : successors.get(n)) {
                int left = indegree.merge(s, -1, Integer::sum);
                if (left == 0) ready.add(s);
            }
        }
        // A cycle cannot be produced through the public builder API; keep output deterministic
        // in case a raw graph ever contains one.
        if (out.size() != set.size()) {
            Set<Node> emitted = new HashSet<>(out);
            for (Node n : sortedByKey(set)) if (!emitted.contains(n)) out.add(n);
        }
        return out;
    }
}
