package com.github.javaparser.metamodel;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MetaModelRegistryTest {

    @AfterEach
    void cleanup() {
        MetaModelRegistry.getInstance().unregister("test");
    }

    @Test
    void registerAndRetrieveExtension() {
        MetaModelRegistry registry = MetaModelRegistry.getInstance();
        List<BaseNodeMetaModel> models = List.of(JavaParserMetaModel.nameExprMetaModel);
        registry.register("test", models);
        assertThat(registry.getNodeMetaModels("test")).isEqualTo(models);
        assertThat(registry.getAllNodeMetaModels()).containsAll(models);
    }

    @Test
    void unregisteredExtensionReturnsEmpty() {
        MetaModelRegistry registry = MetaModelRegistry.getInstance();
        assertThat(registry.getNodeMetaModels("nonexistent")).isEmpty();
    }

    @Test
    void unregisterRemovesExtension() {
        MetaModelRegistry registry = MetaModelRegistry.getInstance();
        List<BaseNodeMetaModel> models = List.of(JavaParserMetaModel.nameExprMetaModel);
        registry.register("test", models);
        registry.unregister("test");
        assertThat(registry.getNodeMetaModels("test")).isEmpty();
    }
}
