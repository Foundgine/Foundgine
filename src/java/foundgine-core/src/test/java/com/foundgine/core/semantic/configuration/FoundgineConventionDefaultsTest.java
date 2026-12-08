package com.foundgine.core.semantic.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.semantic.metadata.ColumnReference;
import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.metadata.FieldMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.RelationshipMetadata;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Java implementation corresponding to the C# {@code FluentConventionDefaultsTests}, {@code FluentRegistrationHelperTests} and
 * {@code FluentConventionMapTests}: an entity map alone defines an entity, a mapped member named {@code id} is the
 * key, a relationship with no connection gets its foreign key from the member names, and the inline registration
 * helpers behave like configuration classes.
 */
class FoundgineConventionDefaultsTest {

    // ---- models ----------------------------------------------------------------------------

    public static final class Thing {
        public int getId() { return 0; }
        public String getName() { return ""; }
    }

    public static final class Keyless {
        public String getName() { return ""; }
    }

    public static final class Author {
        public int getId() { return 0; }
        public String getName() { return ""; }
        public List<Book> getBooks() { return List.of(); }
    }

    public static final class Book {
        public int getId() { return 0; }
        public int getAuthorId() { return 0; }
        public Author getAuthor() { return null; }
    }

    public static final class Writer {
        public int getId() { return 0; }
        public List<Essay> getEssays() { return List.of(); }
    }

    public static final class Essay {
        public int getId() { return 0; }
        public int getPenId() { return 0; }
    }

    // ---- helpers ---------------------------------------------------------------------------

    static final class AuthorModel extends FoundgineModelConfiguration<Author> {
        @Override
        public void configure(FoundgineModelBuilder<Author> model) {
            model.hasRelationship(Author::getBooks).to(Book.class);
        }
    }

    static final class BookModel extends FoundgineModelConfiguration<Book> {
        @Override
        public void configure(FoundgineModelBuilder<Book> model) {
            model.hasRelationship(Book::getAuthor).to(Author.class);
        }
    }

    static final class WriterModel extends FoundgineModelConfiguration<Writer> {
        @Override
        public void configure(FoundgineModelBuilder<Writer> model) {
            model.hasRelationship(Writer::getEssays).to(Essay.class);
        }
    }

    static final class WriterConnections extends FoundgineConnectionConfiguration {
        @Override
        public void configure(FoundgineConnectionBuilder connections) {
            connections.hasRelationship(Writer.class, Essay.class)
                    .using(Writer.class, Essay.class)
                    .hasForeignKey(Essay::getPenId)
                    .references(Writer::getId);
        }
    }

    private static MetadataRegistry build(Consumer<FoundgineModelRegistrar> body) {
        return new FoundgineModel() {
            @Override
            public void configure(FoundgineModelRegistrar model) {
                body.accept(model);
            }
        }.build();
    }

    private static MetadataRegistry build(IFoundgineConfiguration... configurations) {
        return build(model -> {
            for (IFoundgineConfiguration configuration : configurations) model.configure(configuration);
        });
    }

    private static List<EntityMetadata> entities(MetadataRegistry registry) {
        List<EntityMetadata> result = new ArrayList<>();
        registry.entities().forEach(result::add);
        return result;
    }

    private static List<RelationshipMetadata> relationships(MetadataRegistry registry) {
        List<RelationshipMetadata> result = new ArrayList<>();
        registry.relationships().forEach(result::add);
        return result;
    }

    private static String columnName(EntityMetadata entity, ColumnReference reference) {
        return entity.columns().stream()
                .filter(c -> c.id().equals(reference.columnId()))
                .findFirst()
                .orElseThrow()
                .name();
    }

    private static EntityMetadata entity(MetadataRegistry registry, String name) {
        return entities(registry).stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
    }

    // ---- convention defaults -----------------------------------------------------------------

    @Test
    void entityMapAloneDefinesTheEntityAndIdIsTheKey() {
        MetadataRegistry registry = build(new FoundgineIdentityEntityMap<>(Thing.class));

        assertEquals(1, entities(registry).size());
        EntityMetadata entity = entities(registry).get(0);
        assertEquals("Thing", entity.name());
        assertEquals("Thing", entity.effectiveStorageName());
        assertEquals("id", columnName(entity, entity.primaryKey()));
        assertEquals("id", entity.columns().get(0).name());
    }

    @Test
    void inlineRegistrationConfiguresAModelWithoutAClass() {
        MetadataRegistry registry = build(model -> {
            model.semantic(Thing.class, s -> s.toEntity("Items"));
            model.persistence(Thing.class, p -> p.toTable("things"));
            model.identityMap(Thing.class);
        });

        EntityMetadata entity = entities(registry).get(0);
        assertEquals("Items", entity.name());
        assertEquals("things", entity.effectiveStorageName());
    }

    @Test
    void missingIdAndMissingHasKeyIsReported() {
        IllegalStateException error =
                assertThrows(IllegalStateException.class, () -> build(new FoundgineIdentityEntityMap<>(Keyless.class)));

        assertTrue(error.getMessage().contains("Keyless: no key declared"), error.getMessage());
    }

    @Test
    void foreignKeysAreInferredInBothDirectionsFromMemberNames() {
        MetadataRegistry registry =
                build(
                        new AuthorModel(),
                        new BookModel(),
                        new FoundgineIdentityEntityMap<>(Author.class),
                        new FoundgineIdentityEntityMap<>(Book.class));

        EntityMetadata author = entity(registry, "Author");
        EntityMetadata book = entity(registry, "Book");

        RelationshipMetadata books = relationshipFrom(registry, author);
        assertTrue(books.collection());
        assertEquals("id", columnName(author, books.sourceKey()));
        assertEquals("authorId", columnName(book, books.targetKey()));

        RelationshipMetadata owner = relationshipFrom(registry, book);
        assertFalse(owner.collection());
        assertEquals("authorId", columnName(book, owner.sourceKey()));
        assertEquals("id", columnName(author, owner.targetKey()));
    }

    @Test
    void collectionSideAloneFindsTheKeyNamedAfterTheSourceType() {
        MetadataRegistry registry =
                build(
                        new AuthorModel(),
                        new FoundgineIdentityEntityMap<>(Author.class),
                        new FoundgineIdentityEntityMap<>(Book.class));

        EntityMetadata author = entity(registry, "Author");
        EntityMetadata book = entity(registry, "Book");

        assertEquals(1, relationships(registry).size());
        RelationshipMetadata relationship = relationships(registry).get(0);
        assertEquals("authorId", columnName(book, relationship.targetKey()));
        assertEquals("id", columnName(author, relationship.sourceKey()));
    }

    @Test
    void relationshipWithoutAMatchingKeyNameStillNeedsAnExplicitConnection() {
        IllegalStateException error =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                build(
                                        new WriterModel(),
                                        new FoundgineIdentityEntityMap<>(Writer.class),
                                        new FoundgineIdentityEntityMap<>(Essay.class)));

        assertTrue(error.getMessage().contains("no foreign key found by convention"), error.getMessage());
    }

    @Test
    void explicitConnectionResolvesAKeyTheConventionCannotFind() {
        MetadataRegistry registry =
                build(
                        new WriterModel(),
                        new WriterConnections(),
                        new FoundgineIdentityEntityMap<>(Writer.class),
                        new FoundgineIdentityEntityMap<>(Essay.class));

        EntityMetadata essay = entity(registry, "Essay");
        assertEquals(1, relationships(registry).size());
        assertEquals("penId", columnName(essay, relationships(registry).get(0).targetKey()));
    }

    private static RelationshipMetadata relationshipFrom(MetadataRegistry registry, EntityMetadata source) {
        return relationships(registry).stream()
                .filter(r -> r.source().equals(source.entityId()))
                .findFirst()
                .orElseThrow();
    }

    // ---- registration helpers ----------------------------------------------------------------

    @Test
    void identityMapRegistersOneEntity() {
        MetadataRegistry registry = build(m -> m.identityMap(Author.class).identityMap(Book.class));

        assertEquals(
                List.of("Author", "Book"),
                entities(registry).stream().map(EntityMetadata::name).sorted().toList());
    }

    @Test
    void identityMapsMatchesTheSingleTypeForm() {
        MetadataRegistry single = build(m -> m.identityMap(Author.class).identityMap(Book.class));
        MetadataRegistry many = build(m -> m.identityMaps(Author.class, Book.class));

        assertEquals(
                entities(single).stream().map(EntityMetadata::name).sorted().toList(),
                entities(many).stream().map(EntityMetadata::name).sorted().toList());
        assertEquals(
                entities(single).stream().mapToInt(e -> e.columns().size()).sum(),
                entities(many).stream().mapToInt(e -> e.columns().size()).sum());
    }

    @Test
    void identityMapsRejectsNullArguments() {
        assertThrows(NullPointerException.class, () -> build(m -> m.identityMaps(Author.class, null)));
    }

    @Test
    void inlineConnectionBehavesLikeAConnectionClass() {
        MetadataRegistry registry =
                build(m -> m.identityMap(Writer.class)
                        .identityMap(Essay.class)
                        .semantic(Writer.class, s -> s.hasRelationship(Writer::getEssays).to(Essay.class))
                        .connection(c -> c.hasRelationship(Writer.class, Essay.class)
                                .using(Writer.class, Essay.class)
                                .hasForeignKey(Essay::getPenId)
                                .references(Writer::getId)));

        assertEquals(1, relationships(registry).size());
    }

    // ---- entity-map convention ---------------------------------------------------------------

    public enum ItemKind { STANDARD, PREMIUM }

    public static final class Item {
        public int getId() { return 0; }
        public String getName() { return ""; }
        public BigDecimal getPrice() { return null; }
        public ItemKind getKind() { return null; }
        public Item getParent() { return null; }
        public List<Item> getChildren() { return List.of(); }
    }

    public record Product(int id, String name, BigDecimal price, String note) {}

    public record ProductRow(int id, String title, BigDecimal price) {}

    public record Gadget(int id, BigDecimal price) {}

    public record GadgetRow(int id, double price) {}

    static final class ProductMap extends FoundgineEntityMap<Product, ProductRow> {
        @Override
        public void configure(FoundgineEntityMapBuilder<Product, ProductRow> map) {
            map.property(Product::name).to(ProductRow::title);
            map.convention(Product::note);
        }
    }

    static final class StrictProductMap extends FoundgineEntityMap<Product, ProductRow> {
        @Override
        public void configure(FoundgineEntityMapBuilder<Product, ProductRow> map) {
            map.property(Product::name).to(ProductRow::title);
            map.convention();
        }
    }

    static final class GadgetMap extends FoundgineEntityMap<Gadget, GadgetRow> {
        @Override
        public void configure(FoundgineEntityMapBuilder<Gadget, GadgetRow> map) {
            map.convention();
        }
    }

    @Test
    void identityMapMapsValueMembersAndSkipsNavigations() {
        MetadataRegistry registry = build(new FoundgineIdentityEntityMap<>(Item.class));

        EntityMetadata entity = entity(registry, "Item");
        assertEquals(
                List.of("id", "kind", "name", "price"),
                entity.effectiveFields().stream().map(FieldMetadata::name).sorted().toList());
        assertEquals(
                BigDecimal.class,
                entity.effectiveFields().stream().filter(f -> f.name().equals("price")).findFirst().orElseThrow().clrType());
    }

    @Test
    void explicitMappingIsKeptAndConventionFillsTheRestExceptIgnoredMembers() {
        MetadataRegistry registry = build(new ProductMap());

        EntityMetadata entity = entity(registry, "Product");
        assertEquals(
                List.of("name", "id", "price"),
                entity.effectiveFields().stream().map(FieldMetadata::name).toList());

        List<String> columns = entity.columns().stream().map(c -> c.name()).toList();
        assertTrue(columns.contains("title"));
        assertFalse(columns.contains("name"));
        assertFalse(columns.contains("note"));
        assertNotNull(entity.primaryKey());
    }

    @Test
    void conventionRejectsAModelMemberWithoutAStorageMember() {
        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> build(new StrictProductMap()));

        assertTrue(exception.getMessage().contains("Product.note"), exception.getMessage());
    }

    @Test
    void conventionRejectsMembersThatDifferInType() {
        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> build(new GadgetMap()));

        assertTrue(exception.getMessage().contains("Gadget.price"), exception.getMessage());
        assertTrue(exception.getMessage().contains("differs in type"), exception.getMessage());
    }

    // ---- inference edge cases ----------------------------------------------------------------

    public record Shelf(int id, String label) {}

    public record Volume(int id, int shelfId, int lenderId) {}

    public record Person(int id, int parentId) {}

    @Test
    void recordsWithNamedRelationshipsInferTheKeyFromTheRelationshipName() {
        MetadataRegistry registry =
                build(m -> m.identityMaps(Shelf.class, Volume.class)
                        .semantic(Shelf.class, s -> s.hasMany("volumes", Volume.class))
                        .semantic(Volume.class, s -> s.hasOne("shelf", Shelf.class)));

        EntityMetadata shelf = entity(registry, "Shelf");
        EntityMetadata volume = entity(registry, "Volume");
        List<RelationshipMetadata> relationships = relationships(registry);
        assertEquals(2, relationships.size());
        RelationshipMetadata volumes = relationshipFrom(registry, shelf);
        assertTrue(volumes.collection());
        assertEquals("shelfId", columnName(volume, volumes.targetKey()));
        assertEquals("id", columnName(shelf, volumes.sourceKey()));
    }

    @Test
    void relatedMoreThanOnceOrToItselfIsNotInferred() {
        IllegalStateException twice =
                assertThrows(
                        IllegalStateException.class,
                        () -> build(m -> m.identityMaps(Shelf.class, Volume.class)
                                .semantic(Volume.class, s -> {
                                    s.hasOne("shelf", Shelf.class);
                                    s.hasOne("lender", Shelf.class);
                                })));
        assertTrue(twice.getMessage().contains("no foreign key found by convention"), twice.getMessage());

        IllegalStateException self =
                assertThrows(
                        IllegalStateException.class,
                        () -> build(m -> m.identityMap(Person.class)
                                .semantic(Person.class, s -> s.hasOne("parent", Person.class))));
        assertTrue(self.getMessage().contains("no foreign key found by convention"), self.getMessage());
    }
}
