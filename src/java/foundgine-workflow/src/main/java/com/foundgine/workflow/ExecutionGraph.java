package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.*;
import java.util.List;
import java.util.Map;

/** A validated plan: a tree of reads, parents before children. Pure data, safe in workflow code. */
public final class ExecutionGraph {
    public static final int MAX_NODES = 8, MAX_SELECT = 20, MAX_WHERE = 10, MAX_IN = 50, DEFAULT_TAKE = 100, MAX_TAKE = 200;

    /** One read of one domain. {@code select} already holds the join fields the stitcher needs. */
    public record GraphNode(String id, String domain, WorkflowEntity entity, String parentId, WorkflowLink link,
                            List<String> select, List<Map.Entry<String, Object>> where, int take) {}

    private final List<GraphNode> nodes;

    ExecutionGraph(List<GraphNode> nodes) { this.nodes = List.copyOf(nodes); }

    public List<GraphNode> nodes() { return nodes; }
    public GraphNode root() { return nodes.get(0); }

    public List<GraphNode> childrenOf(String id) {
        return nodes.stream().filter(n -> id.equals(n.parentId())).toList();
    }
}
