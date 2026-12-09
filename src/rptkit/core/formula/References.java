package rptkit.core.formula;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** What a formula refers to, by kind, in the order first seen, each name once (case ignored). */
public final class References {

    static final String[] KINDS = {"fields", "formulas", "parameters", "runningtotals", "sqlexpressions",
            "specialfields", "functions", "customfunctions", "variables", "unknown"};

    private final Map<String, Map<String, String>> byKind = new LinkedHashMap<>();
    private final List<Map<String, Object>> variables = new ArrayList<>();

    References() {
        for (String k : KINDS) byKind.put(k, new LinkedHashMap<>());
    }

    void add(String kind, String name) {
        byKind.get(kind).putIfAbsent(name.toLowerCase(Locale.ROOT), name);
    }

    void field(char kind, String name) {
        switch (kind) {
            case '@': add("formulas", name); break;
            case '?': add("parameters", name); break;
            case '#': add("runningtotals", name); break;
            case '%': add("sqlexpressions", name); break;
            default: add("fields", name);
        }
    }

    void variable(String name, String scope, Type type) {
        if (byKind.get("variables").containsKey(name.toLowerCase(Locale.ROOT))) return;
        add("variables", name);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("scope", scope);
        v.put("type", type.name());
        variables.add(v);
    }

    /** The names of one kind: fields (as Table.Field), formulas, parameters, runningtotals, ... */
    public Set<String> get(String kind) {
        Map<String, String> m = byKind.get(kind);
        return m == null ? new LinkedHashSet<>() : new LinkedHashSet<>(m.values());
    }

    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : KINDS) {
            if (k.equals("variables")) m.put(k, variables);
            else m.put(k, new ArrayList<>(byKind.get(k).values()));
        }
        return m;
    }
}
