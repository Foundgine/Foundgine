package com.foundgine.workflow;

import com.foundgine.workflow.ExecutionGraph.GraphNode;
import com.foundgine.workflow.Metadata.*;
import java.util.*;
import java.util.stream.Collectors;

public final class GraphBuilder {
    private static final class Draft {
        final String domain;
        final WorkflowEntity entity;
        final int parent;
        final WorkflowLink link;
        final List<String> select = new ArrayList<>();
        final List<Map.Entry<String, Object>> where = new ArrayList<>();
        Integer take;

        Draft(String domain, WorkflowEntity entity, int parent, WorkflowLink link) {
            this.domain = domain;
            this.entity = entity;
            this.parent = parent;
            this.link = link;
        }
    }

    private final WorkflowModel model;
    private final List<Draft> drafts = new ArrayList<>();
    private int cursor;

    GraphBuilder(WorkflowModel model, String domain, String entity) {
        this.model = model;
        drafts.add(new Draft(domain, model.entity(domain, entity), -1, null));
    }

    /** Fields of the current entity to read. Without a call, every readable field is read. */
    public GraphBuilder select(String... fields) { drafts.get(cursor).select.addAll(Arrays.asList(fields)); return this; }

    /** An equality filter, or an IN filter when the value is a List (an array in C#). */
    public GraphBuilder where(String field, Object value) {
        if (value == null) throw new StitchingException("Filter '" + field + "' has a null value.");
        drafts.get(cursor).where.add(Map.entry(field, value));
        return this;
    }

    public GraphBuilder take(int rows) { drafts.get(cursor).take = rows; return this; }

    /** Follows a link from the root entity. The same link twice is the same read. */
    public GraphBuilder include(String link) { cursor = 0; return follow(link); }

    /** Follows a link from the entity of the last include. */
    public GraphBuilder thenInclude(String link) { return follow(link); }

    private GraphBuilder follow(String name) {
        var parent = drafts.get(cursor);
        var link = model.link(parent.domain, parent.entity.name(), name);
        int existing = -1;
        for (int i = 0; i < drafts.size(); i++)
            if (drafts.get(i).parent == cursor && drafts.get(i).link == link) { existing = i; break; }
        if (existing < 0) {
            drafts.add(new Draft(link.toDomain(), model.entity(link.toDomain(), link.toEntity()), cursor, link));
            existing = drafts.size() - 1;
        }
        cursor = existing;
        return this;
    }

    public ExecutionGraph build() {
        var errors = new ArrayList<String>();
        if (drafts.size() > ExecutionGraph.MAX_NODES)
            errors.add("The plan reads " + drafts.size() + " entities; the limit is " + ExecutionGraph.MAX_NODES + ".");
        if (drafts.get(0).entity.nestedOnly())
            errors.add(drafts.get(0).domain + "." + drafts.get(0).entity.name() + " can only be reached through a relationship.");

        var nodes = new ArrayList<GraphNode>();
        for (int i = 0; i < drafts.size(); i++) {
            var d = drafts.get(i);
            var what = d.domain + "." + d.entity.name();
            if (!d.entity.readable()) errors.add(what + " is not readable by this workflow's role.");

            var select = new ArrayList<>(d.select.isEmpty() ? d.entity.fields() : d.select);
            if (d.link != null) select.add(d.link.toField());
            for (int c = 0; c < drafts.size(); c++)
                if (drafts.get(c).parent == i) select.add(drafts.get(c).link.fromField());
            var distinct = new ArrayList<>(new LinkedHashSet<>(select));
            for (var f : distinct)
                if (!d.entity.fields().contains(f)) errors.add(what + ": field '" + f + "' is not readable.");
            if (distinct.size() > ExecutionGraph.MAX_SELECT)
                errors.add(what + ": select fewer than " + (ExecutionGraph.MAX_SELECT + 1) + " fields.");

            if (d.where.size() > ExecutionGraph.MAX_WHERE) errors.add(what + ": at most " + ExecutionGraph.MAX_WHERE + " filters.");
            for (var w : d.where) {
                if (!d.entity.fields().contains(w.getKey())) errors.add(what + ": cannot filter on '" + w.getKey() + "'.");
                if (w.getKey().equals(model.domain(d.domain).tenantField()))
                    errors.add(what + ": the tenant is fixed by the caller and cannot be filtered.");
                if (w.getValue() instanceof List<?> many && (many.isEmpty() || many.size() > ExecutionGraph.MAX_IN))
                    errors.add(what + ": a filter list holds 1 to " + ExecutionGraph.MAX_IN + " values.");
            }

            int take = d.take != null ? d.take : ExecutionGraph.DEFAULT_TAKE;
            if (take < 1 || take > ExecutionGraph.MAX_TAKE) errors.add(what + ": take must be 1 to " + ExecutionGraph.MAX_TAKE + ".");

            nodes.add(new GraphNode("n" + i, d.domain, d.entity, d.parent < 0 ? null : "n" + d.parent, d.link,
                List.copyOf(distinct), List.copyOf(d.where), take));
        }

        if (!errors.isEmpty())
            throw new StitchingException("The plan is invalid:\n" + errors.stream().map(e -> " - " + e).collect(Collectors.joining("\n")));
        return new ExecutionGraph(nodes);
    }
}
