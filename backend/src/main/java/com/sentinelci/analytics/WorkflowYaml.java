package com.sentinelci.analytics;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

final class WorkflowYaml {
    private WorkflowYaml() {}

    static Object load(String definition) {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        options.setCodePointLimit(256_000);
        return new Yaml(new SafeConstructor(options)).load(definition);
    }
}
