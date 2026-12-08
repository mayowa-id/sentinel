package com.sentinelci.analytics;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

public final class WorkflowCriticalPath {
    private WorkflowCriticalPath() {}

    public static Long durationMs(OffsetDateTime start, OffsetDateTime end) {
        return start == null || end == null || end.isBefore(start) ? null : Duration.between(start, end).toMillis();
    }

    public static Result analyze(String definition, List<Timing> timings) {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        options.setCodePointLimit(256_000);
        try {
            Object document = new Yaml(new SafeConstructor(options)).load(definition);
            if (!(document instanceof Map<?, ?> workflow)
                    || !(workflow.get("jobs") instanceof Map<?, ?> jobs) || jobs.isEmpty() || jobs.size() > 256) {
                return Result.unavailable("unsupported_workflow");
            }
            var durations = new HashMap<String, Long>();
            for (Timing timing : timings) {
                if (timing.durationMs() == null || timing.durationMs() < 0
                        || durations.putIfAbsent(timing.name(), timing.durationMs()) != null) {
                    return Result.unavailable("incomplete_job_timings");
                }
            }
            var graph = new TreeMap<String, Node>();
            for (var entry : jobs.entrySet()) {
                if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof Map<?, ?> job)
                        || job.containsKey("strategy") || job.containsKey("uses") || job.containsKey("<<")) {
                    return Result.unavailable("unsupported_workflow");
                }
                Object label = job.containsKey("name") ? job.get("name") : id;
                if (!(label instanceof String name) || name.contains("${{")) {
                    return Result.unavailable("unsupported_workflow");
                }
                Long duration = durations.remove(name);
                if (duration == null) {
                    return Result.unavailable("unmatched_jobs");
                }
                graph.put(id, new Node(name, duration, dependencies(job.get("needs"))));
            }
            if (!durations.isEmpty()) {
                return Result.unavailable("unmatched_jobs");
            }
            return longestPath(graph);
        } catch (YAMLException | IllegalArgumentException | ArithmeticException invalid) {
            return Result.unavailable("invalid_graph");
        }
    }

    private static List<String> dependencies(Object value) {
        if (value == null) return List.of();
        if (value instanceof String id && !id.isBlank()) return List.of(id);
        if (value instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
            return list.stream().map(String.class::cast).sorted().toList();
        }
        throw new IllegalArgumentException("Invalid needs declaration");
    }

    private static Result longestPath(Map<String, Node> graph) {
        var visited = new HashMap<String, Path>();
        String end = null;
        for (String id : graph.keySet()) {
            var path = visit(graph, id, visited, new HashSet<>());
            if (end == null || path.duration() > visited.get(end).duration()) end = id;
        }
        long duration = visited.get(end).duration();
        var jobs = new ArrayList<PathJob>();
        for (String id = end; id != null; id = visited.get(id).predecessor()) {
            Node node = graph.get(id);
            jobs.add(new PathJob(id, node.name(), node.duration()));
        }
        Collections.reverse(jobs);
        return new Result("available", null, duration, List.copyOf(jobs));
    }

    private static Path visit(Map<String, Node> graph, String id, Map<String, Path> visited, HashSet<String> active) {
        if (visited.containsKey(id)) return visited.get(id);
        Node node = graph.get(id);
        if (node == null || !active.add(id)) throw new IllegalArgumentException("Invalid dependency graph");
        String predecessor = null;
        long longest = 0;
        for (String dependency : node.needs()) {
            long length = visit(graph, dependency, visited, active).duration();
            if (predecessor == null || length > longest) {
                predecessor = dependency;
                longest = length;
            }
        }
        active.remove(id);
        var path = new Path(Math.addExact(node.duration(), longest), predecessor);
        visited.put(id, path);
        return path;
    }

    private record Node(String name, long duration, List<String> needs) {}
    private record Path(long duration, String predecessor) {}
    public record Timing(String name, Long durationMs) {}
    public record PathJob(String id, String name, long durationMs) {}
    public record Result(String status, String reason, Long durationMs, List<PathJob> jobs) {
        public static Result unavailable(String reason) {
            return new Result("unavailable", reason, null, List.of());
        }
    }
}
