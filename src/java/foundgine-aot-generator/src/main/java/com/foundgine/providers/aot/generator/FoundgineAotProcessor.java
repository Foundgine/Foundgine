package com.foundgine.providers.aot.generator;

import com.foundgine.providers.aot.FoundgineAlias;
import com.foundgine.providers.aot.FoundgineAuthorizationDeclaration;
import com.foundgine.providers.aot.FoundgineEntity;
import com.foundgine.providers.aot.FoundgineEvent;
import com.foundgine.providers.aot.FoundgineField;
import com.foundgine.providers.aot.FoundgineRelationship;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIrJson;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.processing.AbstractProcessor;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;

/**
 * Compile-time Foundgine metadata generator.
 *
 * <p>The generated metadata is ordinary Java source. Runtime reflection is not required to
 * construct the metadata registry.
 *
 * <p>Column identity is deliberately centralized in {@link #columnId(TypeElement, VariableElement)}
 * so that column metadata, field metadata, primary-key references, temporal references, and
 * relationship references all use the same identity calculation.
 */
@SupportedAnnotationTypes("*")
@SupportedOptions({"foundgine.generated.package", "foundgine.generated.name"})
public final class FoundgineAotProcessor extends AbstractProcessor {

    private static final String DEFAULT_PACKAGE = "com.foundgine.generated";

    private static final String DEFAULT_NAME = "GeneratedFoundgineMetadata";

    private Types typeUtils() {
        return processingEnv.getTypeUtils();
    }

    private Elements elementUtils() {
        return processingEnv.getElementUtils();
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {

        if (roundEnv.processingOver()) {
            return false;
        }

        generateAuthorizationDeclarations(roundEnv);
        generateFluentAuthorizationDeclarations(roundEnv);
        Set<? extends Element> annotated = roundEnv.getElementsAnnotatedWith(FoundgineEntity.class);
        Set<? extends Element> ormAnnotated = roundEnv.getElementsAnnotatedWith(com.foundgine.providers.aot.FoundgineOrmEntity.class);
        Set<? extends Element> authorizationAnnotated = roundEnv.getElementsAnnotatedWith(FoundgineAuthorizationDeclaration.class);
        if (annotated.isEmpty() && ormAnnotated.isEmpty() && authorizationAnnotated.isEmpty()) return false;

        List<TypeElement> entities = new ArrayList<>();
        for (Element element : annotated) if (element instanceof TypeElement type) entities.add(type);
        entities.sort(Comparator.comparing(this::entityName)
                .thenComparing(type -> type.getQualifiedName().toString()));

        List<TypeElement> ormEntities = new ArrayList<>();
        for (Element element : ormAnnotated) if (element instanceof TypeElement type) ormEntities.add(type);
        ormEntities.sort(Comparator.comparing(type -> type.getQualifiedName().toString()));

        try {
            if (!entities.isEmpty()) {
                validateEntities(entities);
                generate(entities);
            }
            if (!ormEntities.isEmpty()) { generateJpaModels(ormEntities); generateOrmMaps(ormEntities); }
        } catch (IOException | RuntimeException ex) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "Foundgine AOT generation failed: " + ex.getMessage());
        }

        return false;
    }

    /** Extracts authorization declarations from FoundgineModel.configure(...) source, without an IR annotation. */
    private void generateFluentAuthorizationDeclarations(RoundEnvironment roundEnv) {
        TypeElement base = elementUtils().getTypeElement("com.foundgine.core.semantic.configuration.FoundgineModel");
        if (base == null) return;
        Trees trees = Trees.instance(processingEnv);
        for (Element root : roundEnv.getRootElements()) {
            if (!(root instanceof TypeElement model) || !typeUtils().isSubtype(model.asType(), base.asType())) continue;
            TreePath path = trees.getPath(model);
            if (path == null) continue;
            ClassTree classTree = (ClassTree) path.getLeaf();
            MethodTree configure = classTree.getMembers().stream().filter(m -> m instanceof MethodTree)
                    .map(m -> (MethodTree) m).filter(m -> m.getName().contentEquals("configure") && m.getBody() != null)
                    .findFirst().orElse(null);
            if (configure == null) continue;
            TreePath configurePath = new TreePath(path, configure);
            List<MethodInvocationTree> calls = new ArrayList<>();
            new TreePathScanner<Void, Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                    calls.add(node);
                    return super.visitMethodInvocation(node, unused);
                }
            }.scan(configurePath, null);
            calls.sort(Comparator.comparingLong(c -> trees.getSourcePositions().getEndPosition(path.getCompilationUnit(), c)));
            try {
                String json = fluentAuthorizationJson(model, calls);
                if (json == null) continue;
                String narrowing = fluentNarrowingCalls(calls);
                AuthorizationDeclarationIr declaration = AuthorizationDeclarationIrJson.deserialize(json).normalize();
                String packageName = elementUtils().getPackageOf(model).getQualifiedName().toString();
                String simple = model.getSimpleName().toString();
                if (simple.endsWith("AuthorizationModel")) simple = simple.substring(0, simple.length() - "AuthorizationModel".length());
                else if (simple.endsWith("Model")) simple = simple.substring(0, simple.length() - 5);
                String generatedName = "Generated" + simple + "AuthorizationDeclaration";
                String qualifiedName = packageName.isEmpty() ? generatedName : packageName + "." + generatedName;
                JavaFileObject file = processingEnv.getFiler().createSourceFile(qualifiedName, model);
                try (Writer writer = file.openWriter()) {
                    if (!packageName.isEmpty()) writer.write("package " + packageName + ";\n\n");
                    writer.write("/** Generated from the fluent Foundgine authorization declaration. */\n");
                    writer.write("public final class " + generatedName + " {\n    private " + generatedName + "() {}\n");
                    writer.write("    public static final int SCHEMA_VERSION = " + declaration.schemaVersion() + ";\n");
                    writer.write("    public static com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr createDeclaration() {\n");
                    writer.write("        return " + authorizationIrExpression(declaration) + ";\n");
                    writer.write("    }\n");
                    writer.write("    public static com.foundgine.runtime.authorization.FoundgineAuthorizationModel createAuthorizationModel(java.util.Map<String, Class<?>> entityTypes) {\n");
                    writer.write("        return com.foundgine.runtime.authorization.FoundgineAuthorizationModel.fromGeneratedDeclaration(createDeclaration(), entityTypes)" + narrowing + ";\n");
                    writer.write("    }\n");
                    writer.write("    private static Class<?> entityType(java.util.Map<String, Class<?>> entityTypes, String name) {\n");
                    writer.write("        Class<?> type = entityTypes.get(name);\n");
                    writer.write("        if (type == null) throw new IllegalStateException(\"Generated claim scope requires application type '\" + name + \"'.\");\n");
                    writer.write("        return type;\n");
                    writer.write("    }\n}\n");
                }
            } catch (IOException | IllegalArgumentException ex) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "Foundgine fluent authorization generation failed: " + ex.getMessage(), model);
            }
        }
    }

    /** Emits typed Java record construction; generated application code does not parse JSON at startup. */
    private static String authorizationIrExpression(AuthorizationDeclarationIr declaration) {
        String prefix = "com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr";
        String claims = declaration.claims().stream().map(x -> "new " + prefix + ".Claim(" + javaStringLiteral(x.member()) + ", "
                + javaStringLiteral(x.claimName()) + ", " + prefix + ".ScalarType." + x.scalarType().name() + ")").collect(java.util.stream.Collectors.joining(", "));
        String entities = declaration.entities().stream().map(x -> "new " + prefix + ".Entity(" + javaStringLiteral(x.semanticId()) + ", "
                + javaStringLiteral(x.sourceType()) + ")").collect(java.util.stream.Collectors.joining(", "));
        String roles = declaration.roles().stream().map(role -> "new " + prefix + ".Role(" + javaStringLiteral(role.name()) + ", java.util.List.of("
                + role.grants().stream().map(grant -> "new " + prefix + ".Grant(" + javaStringLiteral(grant.entityId()) + ", java.util.List.of("
                    + grant.operations().stream().map(x -> prefix + ".Operation." + x.name()).collect(java.util.stream.Collectors.joining(", ")) + "), "
                    + prefix + ".Scope." + grant.scope().name() + ", " + authorizationPredicateExpression(grant.predicate(), prefix) + ", java.util.List.of("
                    + grant.fields().stream().map(field -> "new " + prefix + ".MemberGrant(" + javaStringLiteral(field.member()) + ", java.util.List.of("
                        + field.operations().stream().map(x -> prefix + ".Operation." + x.name()).collect(java.util.stream.Collectors.joining(", ")) + "))")
                        .collect(java.util.stream.Collectors.joining(", ")) + "), java.util.List.of("
                    + grant.relationships().stream().map(field -> "new " + prefix + ".MemberGrant(" + javaStringLiteral(field.member()) + ", java.util.List.of("
                        + field.operations().stream().map(x -> prefix + ".Operation." + x.name()).collect(java.util.stream.Collectors.joining(", ")) + "))")
                        .collect(java.util.stream.Collectors.joining(", ")) + "), java.util.List.of("
                    + grant.capabilities().stream().map(FoundgineAotProcessor::javaStringLiteral).collect(java.util.stream.Collectors.joining(", ")) + "), java.util.List.of("
                    + grant.capabilityConditions().stream().map(c -> capabilityConditionExpression(c, prefix))
                        .collect(java.util.stream.Collectors.joining(", ")) + "), " + fieldSelectionExpression(grant.fieldSelection(), prefix) + ")")
                .collect(java.util.stream.Collectors.joining(", ")) + "))").collect(java.util.stream.Collectors.joining(", "));
        String overlays = declaration.overlays().stream().map(x -> "new " + prefix + ".Overlay(" + prefix + ".OverlayOperation." + x.operation().name()
                + ", " + javaStringLiteral(x.target()) + ", " + javaStringLiteral(x.source()) + ")").collect(java.util.stream.Collectors.joining(", "));
        return "new " + prefix + "(" + declaration.schemaVersion() + ", " + javaStringLiteral(declaration.actorType())
                + ", java.util.List.of(" + claims + "), java.util.List.of(" + entities + "), java.util.List.of(" + roles
                + "), java.util.List.of(" + overlays + ")).normalize()";
    }

    private static String capabilityConditionExpression(AuthorizationDeclarationIr.CapabilityCondition condition, String prefix) {
        return "new " + prefix + ".CapabilityCondition(" + javaStringLiteral(condition.capability()) + ", "
                + authorizationPredicateExpression(condition.predicate(), prefix) + ", "
                + (condition.maxAgeSeconds() == null ? "null" : "Long.valueOf(" + condition.maxAgeSeconds() + "L)") + ", "
                + (condition.authTimeClaim() == null ? "null" : javaStringLiteral(condition.authTimeClaim())) + ", java.util.List.of("
                + condition.evidence().stream().map(e -> "new " + prefix + ".Evidence(" + javaStringLiteral(e.claimName()) + ", "
                        + (e.value() == null ? "null" : javaStringLiteral(e.value())) + ", "
                        + (e.pattern() == null ? "null" : javaStringLiteral(e.pattern())) + ", "
                        + (e.minLength() == null ? "null" : "Integer.valueOf(" + e.minLength() + ")") + ", "
                        + (e.maxLength() == null ? "null" : "Integer.valueOf(" + e.maxLength() + ")") + ")")
                        .collect(java.util.stream.Collectors.joining(", ")) + "))";
    }

    private static String fieldSelectionExpression(AuthorizationDeclarationIr.FieldSelection selection, String prefix) {
        if (selection == null) return "null";
        return "new " + prefix + ".FieldSelection(" + prefix + ".FieldMode." + selection.mode().name()
                + ", java.util.List.of(" + selection.except().stream().map(FoundgineAotProcessor::javaStringLiteral)
                .collect(java.util.stream.Collectors.joining(", ")) + "))";
    }

    private static String authorizationPredicateExpression(AuthorizationDeclarationIr.Predicate predicate, String prefix) {
        if (predicate == null) return "null";
        if (predicate instanceof AuthorizationDeclarationIr.Constant x) return "new " + prefix + ".Constant(" + x.value() + ")";
        if (predicate instanceof AuthorizationDeclarationIr.Actor x) return "new " + prefix + ".Actor(" + javaStringLiteral(x.name()) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.Resource x) return "new " + prefix + ".Resource(" + javaStringLiteral(x.name()) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.Equal x) return "new " + prefix + ".Equal(" + authorizationPredicateExpression(x.left(), prefix) + ", " + authorizationPredicateExpression(x.right(), prefix) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.NotEqual x) return "new " + prefix + ".NotEqual(" + authorizationPredicateExpression(x.left(), prefix) + ", " + authorizationPredicateExpression(x.right(), prefix) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.And x) return "new " + prefix + ".And(" + authorizationPredicateExpression(x.left(), prefix) + ", " + authorizationPredicateExpression(x.right(), prefix) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.Or x) return "new " + prefix + ".Or(" + authorizationPredicateExpression(x.left(), prefix) + ", " + authorizationPredicateExpression(x.right(), prefix) + ")";
        if (predicate instanceof AuthorizationDeclarationIr.Not x) return "new " + prefix + ".Not(" + authorizationPredicateExpression(x.operand(), prefix) + ")";
        throw new IllegalArgumentException("Unsupported generated authorization predicate: " + predicate);
    }

    private String fluentAuthorizationJson(TypeElement model, List<MethodInvocationTree> calls) {
        String actor = null;
        String activeRole = null;
        Map<String, String> claims = new java.util.TreeMap<>();
        Map<String, Map<String, FluentGrant>> roles = new java.util.TreeMap<>();
        Map<String, String> entities = new java.util.TreeMap<>();
        for (MethodInvocationTree call : calls) {
            String method = invocationName(call);
            List<? extends ExpressionTree> args = call.getArguments();
            if (method.equals("authorization") && !args.isEmpty()) {
                // FoundgineAuthorization.authorization(model, Actor.class): the actor type is the last argument.
                actor = args.get(args.size() - 1).toString().replace(".class", "");
            } else if (method.equals("claim") && args.size() >= 2) {
                String member = methodReferenceName(args.get(0));
                String claim = literalString(args.get(1));
                if (member != null && claim != null) claims.put(pascal(member), claim);
            } else if (method.equals("role") && !args.isEmpty()) {
                activeRole = literalString(args.get(0));
                if (activeRole != null) roles.computeIfAbsent(activeRole, ignored -> new java.util.TreeMap<>());
            } else if (activeRole != null) {
                String entityType = null;
                if (!args.isEmpty()) entityType = args.get(0).toString().replace(".class", "");
                if (entityType == null || entityType.equals(args.get(0).toString())) {
                    // Fluent methods with class literals are the Java API's entity selector.
                    if (args.isEmpty() || !args.get(0).toString().endsWith(".class")) continue;
                }
                if (entityType == null) continue;
                String entity = entityType.substring(entityType.lastIndexOf('.') + 1);
                entities.put(entity, entity);
                Map<String, FluentGrant> grants = roles.get(activeRole);
                if (method.equals("read") || method.equals("readNested") || method.equals("readWhere")
                        || method.equals("overrideRead") || method.equals("overrideReadNested") || method.equals("overrideReadWhere")) {
                    boolean replace = method.startsWith("override");
                    FluentGrant grant = grants.get(entity);
                    if (grant != null && grant.hasRead() && !replace)
                        throw new IllegalArgumentException("Duplicate entity read declaration for role '" + activeRole + "' and entity '" + entity + "'; use overrideRead(...) for an explicit replacement.");
                    if (replace || grant == null) grant = new FluentGrant(entity);
                    boolean nested = method.equals("readNested") || method.equals("overrideReadNested");
                    grant.setRead(nested ? "nested" : "root", null);
                    if (method.equals("readWhere") || method.equals("overrideReadWhere")) {
                        if (args.size() < 3) throw new IllegalArgumentException(method + " requires entity, actor member reference, and resource member reference.");
                        String actorMember = methodReferenceName(args.get(1));
                        String resourceMember = methodReferenceName(args.get(2));
                        if (actorMember == null || resourceMember == null) throw new IllegalArgumentException(method + " currently supports direct method references only.");
                        grant.predicate = "{\"kind\":\"equal\",\"left\":{\"kind\":\"actor\",\"name\":" + json(pascal(actorMember)) + "},\"right\":{\"kind\":\"resource\",\"name\":" + json(pascal(resourceMember)) + "}}";
                    }
                    grants.put(entity, grant);
                } else if (method.equals("create") || method.equals("update") || method.equals("delete")) {
                    FluentGrant grant = grants.computeIfAbsent(entity, FluentGrant::new);
                    grant.operations.add(method);
                } else if (method.equals("fieldRead") || method.equals("fieldWrite") || method.equals("relationshipRead") || method.equals("relationshipWrite")) {
                    if (args.size() < 2) throw new IllegalArgumentException(method + " requires an entity class and direct property reference.");
                    String member = method.startsWith("relationship") ? literalString(args.get(1)) : null;
                    if (member == null) member = methodReferenceName(args.get(1));
                    if (member == null || member.isBlank()) throw new IllegalArgumentException(method + " requires a direct property reference or a non-blank semantic relationship name.");
                    FluentGrant grant = grants.computeIfAbsent(entity, FluentGrant::new);
                    Map<String, java.util.Set<String>> target = method.startsWith("relationship") ? grant.relationships : grant.fields;
                    String semanticMember = method.startsWith("relationship") && literalString(args.get(1)) != null ? member.trim() : pascal(member);
                    target.computeIfAbsent(semanticMember, ignored -> new java.util.TreeSet<>()).add(method.endsWith("Write") ? "update" : "read");
                } else if (method.equals("fields")) {
                    if (args.size() != 2 || !(args.get(1) instanceof LambdaExpressionTree lambda))
                        throw new IllegalArgumentException("fields requires an entity class and an expression lambda; block lambdas are not supported.");
                    FluentGrant fieldGrant = grants.computeIfAbsent(entity, FluentGrant::new);
                    applyFieldSelection(lambda, entity, fieldGrant);
                } else if (method.equals("capability")) {
                    if (args.size() < 2 || literalString(args.get(1)) == null) throw new IllegalArgumentException("capability requires a constant name.");
                    String capabilityName = literalString(args.get(1)).trim();
                    if (capabilityName.isEmpty()) throw new IllegalArgumentException("capability requires a constant name.");
                    FluentGrant capabilityGrant = grants.computeIfAbsent(entity, FluentGrant::new);
                    if (args.size() == 2) {
                        capabilityGrant.capabilities.add(capabilityName);
                    } else if (args.size() == 3) {
                        // Mirrors the runtime builder: the conditioned form is declared once, with its conditions.
                        if (capabilityGrant.capabilities.contains(capabilityName))
                            throw new IllegalArgumentException("Capability '" + capabilityName + "' is already declared on '" + entity + "' for role '" + activeRole + "'; declare it once, with its conditions.");
                        // Conditions are never dropped: dropping them would widen the capability, so anything unsupported throws.
                        String condition = capabilityConditionJson(capabilityName, args.get(2));
                        capabilityGrant.capabilities.add(capabilityName);
                        if (condition != null) capabilityGrant.capabilityConditions.put(capabilityName, condition);
                    } else throw new IllegalArgumentException("capability takes an entity class, a constant name and optionally a condition lambda.");
                } else if (method.toLowerCase(java.util.Locale.ROOT).startsWith("overlay")) {
                    throw new IllegalArgumentException("Overlay fluent authoring is not exposed by this builder; overlays must not be inferred from generator-only syntax.");
                } else if (method.toLowerCase(java.util.Locale.ROOT).startsWith("create")
                        || method.toLowerCase(java.util.Locale.ROOT).startsWith("update")
                        || method.toLowerCase(java.util.Locale.ROOT).startsWith("delete")
                        || method.toLowerCase(java.util.Locale.ROOT).startsWith("field")
                        || method.toLowerCase(java.util.Locale.ROOT).startsWith("relationship")
                        || method.toLowerCase(java.util.Locale.ROOT).startsWith("capability")) {
                    throw new IllegalArgumentException("Unsupported authorization fluent declaration '" + method + "'.");
                }
            }
        }
        if (actor == null) return null;
        if (roles.isEmpty()) throw new IllegalArgumentException("No supported authorization declarations were found.");
        boolean conditioned = roles.values().stream().anyMatch(grants -> grants.values().stream().anyMatch(g -> !g.capabilityConditions.isEmpty()));
        boolean selected = roles.values().stream().anyMatch(grants -> grants.values().stream().anyMatch(g -> g.fieldSelection != null));
        int schemaVersion = conditioned ? AuthorizationDeclarationIr.CAPABILITY_CONDITIONS_SCHEMA_VERSION
                : selected ? AuthorizationDeclarationIr.FIELD_SELECTIONS_SCHEMA_VERSION : AuthorizationDeclarationIr.CURRENT_SCHEMA_VERSION;
        StringBuilder out = new StringBuilder("{\"schemaVersion\":" + schemaVersion
                + ",\"actorType\":").append(json(actor)).append(",\"claims\":[");
        boolean first = true;
        for (Map.Entry<String, String> entry : claims.entrySet()) {
            if (!first) out.append(','); first = false;
            String scalar = actorScalarType(model, actor, entry.getKey());
            out.append("{\"member\":").append(json(entry.getKey())).append(",\"claimName\":").append(json(entry.getValue())).append(",\"scalarType\":").append(json(scalar)).append('}');
        }
        out.append("],\"entities\":["); first = true;
        for (Map.Entry<String, String> entry : entities.entrySet()) { if (!first) out.append(','); first = false; out.append("{\"semanticId\":").append(json(entry.getKey())).append(",\"sourceType\":").append(json(entry.getValue())).append('}'); }
        out.append("],\"roles\":["); first = true;
        for (Map.Entry<String, Map<String, FluentGrant>> role : roles.entrySet()) {
            if (!first) out.append(','); first = false;
            out.append("{\"name\":").append(json(role.getKey())).append(",\"grants\":[")
                    .append(role.getValue().values().stream().map(FluentGrant::toJson).collect(java.util.stream.Collectors.joining(","))).append("]}");
        }
        return out.append("],\"overlays\":[]}").toString();
    }

    private static void applyFieldSelection(LambdaExpressionTree lambda, String entity, FluentGrant grant) {
        if (!(lambda.getBody() instanceof ExpressionTree body))
            throw new IllegalArgumentException("fields(...) on '" + entity + "': block lambda bodies cannot be mirrored exactly.");
        if (lambda.getParameters().size() != 1)
            throw new IllegalArgumentException("fields(...) requires exactly one selection-builder lambda parameter.");
        String parameter = lambda.getParameters().get(0).getName().toString();
        List<MethodInvocationTree> chain = new ArrayList<>();
        ExpressionTree root = collectSelectionChain(body, chain);
        if (!(root instanceof IdentifierTree identifier) || !identifier.getName().contentEquals(parameter))
            throw new IllegalArgumentException("fields(...) selection chain must start from its lambda parameter '" + parameter + "'.");
        java.util.Collections.reverse(chain);
        String mode = grant.fieldSelectionMode;
        java.util.Set<String> except = new java.util.TreeSet<>(grant.fieldSelectionExcept);
        for (MethodInvocationTree call : chain) {
            String method = invocationName(call);
            List<? extends ExpressionTree> args = call.getArguments();
            switch (method) {
                case "includeAll" -> {
                    if (!args.isEmpty()) throw new IllegalArgumentException("includeAll() takes no arguments.");
                    mode = "includeAll";
                    except.clear();
                }
                case "excludeAll" -> {
                    if (!args.isEmpty()) throw new IllegalArgumentException("excludeAll() takes no arguments.");
                    mode = "excludeAll";
                    except.clear();
                }
                case "include", "exclude" -> {
                    if (args.isEmpty()) throw new IllegalArgumentException(method + "() requires at least one direct property reference.");
                    if (method.equals("include") && mode.equals("includeAll") && except.isEmpty())
                        throw new IllegalArgumentException("include(...) has no prior exclusion; call excludeAll() or exclude(...) first.");
                    for (ExpressionTree arg : args) {
                        String member = methodReferenceName(arg);
                        if (member == null)
                            throw new IllegalArgumentException("fields(...) " + method + " supports direct method references only; unsupported member '" + arg + "'.");
                        String semantic = pascal(member);
                        if (method.equals("include")) {
                            if (mode.equals("excludeAll")) except.add(semantic);
                            else except.remove(semantic);
                        } else {
                            if (mode.equals("includeAll")) except.add(semantic);
                            else except.remove(semantic);
                        }
                    }
                }
                default -> throw new IllegalArgumentException("fields(...) on '" + entity + "' contains unsupported selection operation '" + method + "'.");
            }
        }
        grant.fieldSelectionMode = mode;
        grant.fieldSelectionExcept.clear();
        grant.fieldSelectionExcept.addAll(except);
        grant.fieldSelection = "{\"mode\":" + json(mode) + ",\"except\":[" +
                except.stream().map(FoundgineAotProcessor::json).collect(java.util.stream.Collectors.joining(",")) + "]}";
    }

    private static ExpressionTree collectSelectionChain(ExpressionTree expression, List<MethodInvocationTree> calls) {
        if (!(expression instanceof MethodInvocationTree call))
            throw new IllegalArgumentException("fields(...) must be a direct fluent selection chain; unsupported expression '" + expression + "'.");
        ExpressionTree select = call.getMethodSelect();
        if (!(select instanceof MemberSelectTree member))
            throw new IllegalArgumentException("fields(...) must use direct fluent selection calls.");
        ExpressionTree receiver = member.getExpression();
        ExpressionTree root = receiver instanceof MethodInvocationTree previous
                ? collectSelectionChain(previous, calls) : receiver;
        calls.add(call);
        return root;
    }

    private static final class FluentGrant {
        final String entity;
        String scope = "none";
        String predicate;
        final java.util.Set<String> operations = new java.util.TreeSet<>();
        final Map<String, java.util.Set<String>> fields = new java.util.TreeMap<>();
        final Map<String, java.util.Set<String>> relationships = new java.util.TreeMap<>();
        final java.util.Set<String> capabilities = new java.util.TreeSet<>();
        final Map<String, String> capabilityConditions = new java.util.TreeMap<>();
        String fieldSelection;
        String fieldSelectionMode = "includeAll";
        final java.util.Set<String> fieldSelectionExcept = new java.util.TreeSet<>();
        FluentGrant(String entity) { this.entity = entity; }
        boolean hasRead() { return operations.contains("read"); }
        void setRead(String scope, String predicate) { this.scope = scope; this.predicate = predicate; operations.add("read"); }
        String memberJson(Map<String, java.util.Set<String>> members) {
            return "[" + members.entrySet().stream().map(e -> "{\"member\":" + json(e.getKey()) + ",\"operations\":[" + e.getValue().stream().map(FoundgineAotProcessor::json).collect(java.util.stream.Collectors.joining(",")) + "]}").collect(java.util.stream.Collectors.joining(",")) + "]";
        }
        String toJson() {
            return "{\"entityId\":" + json(entity) + ",\"operations\":[" + operations.stream().map(FoundgineAotProcessor::json).collect(java.util.stream.Collectors.joining(",")) + "],\"scope\":" + json(scope)
                    + (predicate == null ? "" : ",\"predicate\":" + predicate) + ",\"fields\":" + memberJson(fields) + ",\"relationships\":" + memberJson(relationships)
                    + ",\"capabilities\":[" + capabilities.stream().map(FoundgineAotProcessor::json).collect(java.util.stream.Collectors.joining(",")) + "]"
                    + (capabilityConditions.isEmpty() ? "" : ",\"capabilityConditions\":[" + String.join(",", capabilityConditions.values()) + "]")
                    + (fieldSelection == null ? "" : ",\"fieldSelection\":" + fieldSelection) + "}";
        }
    }

    private String actorScalarType(TypeElement model, String actorName, String member) {
        String packageName = elementUtils().getPackageOf(model).getQualifiedName().toString();
        TypeElement actor = null;
        for (Element nested : model.getEnclosedElements()) {
            if (nested instanceof TypeElement candidate && candidate.getSimpleName().contentEquals(actorName)) { actor = candidate; break; }
        }
        if (actor == null) actor = elementUtils().getTypeElement(actorName.contains(".") ? actorName : (packageName.isEmpty() ? actorName : packageName + "." + actorName));
        String javaMember = member.isEmpty() ? member : Character.toLowerCase(member.charAt(0)) + member.substring(1);
        if (actor == null) return "string";
        for (Element element : actor.getEnclosedElements()) {
            if (!element.getSimpleName().contentEquals(javaMember) && !element.getSimpleName().contentEquals(member)) continue;
            String type = element.asType().toString();
            if (type.equals("int") || type.equals("java.lang.Integer")) return "int32";
            if (type.equals("long") || type.equals("java.lang.Long")) return "int64";
            if (type.equals("java.util.UUID")) return "uuid";
        }
        return "string";
    }

    private static String invocationName(MethodInvocationTree call) {
        ExpressionTree select = call.getMethodSelect();
        return select instanceof MemberSelectTree member ? member.getIdentifier().toString() : select.toString();
    }
    private static String methodReferenceName(ExpressionTree expression) {
        return expression instanceof MemberReferenceTree reference ? reference.getName().toString() : null;
    }
    private static String literalString(ExpressionTree expression) {
        return expression instanceof LiteralTree literal && literal.getValue() instanceof String value ? value : null;
    }

    private static int intLiteral(String capability, ExpressionTree expression, String name) {
        if (expression instanceof LiteralTree literal && literal.getValue() instanceof Integer value) return value;
        throw new IllegalArgumentException("Capability '" + capability + "': requiresEvidenceFormat " + name + " must be an integer literal.");
    }

    private static String semanticMember(String reference) {
        String name = reference;
        if (name.length() > 3 && name.startsWith("get") && Character.isUpperCase(name.charAt(3))) name = name.substring(3);
        else if (name.length() > 2 && name.startsWith("is") && Character.isUpperCase(name.charAt(2))) name = name.substring(2);
        return pascal(name);
    }

    /**
     * ClaimScope and ReadOnlyWhen only remove access. They are emitted as model overlays rather than IR grants;
     * anything that cannot be mirrored exactly is rejected, because dropping it would widen access.
     */
    private static String fluentNarrowingCalls(List<MethodInvocationTree> calls) {
        StringBuilder out = new StringBuilder();
        for (MethodInvocationTree call : calls) {
            String method = invocationName(call);
            List<? extends ExpressionTree> args = call.getArguments();
            if (method.equals("readOnlyWhen")) {
                String claim = args.size() == 2 ? literalString(args.get(0)) : null;
                String value = args.size() == 2 ? literalString(args.get(1)) : null;
                if (claim == null || claim.isBlank() || value == null || value.isBlank())
                    throw new IllegalArgumentException("readOnlyWhen requires a constant claim name and a constant value.");
                out.append("\n                .withReadOnlyWhen(").append(javaStringLiteral(claim.trim())).append(", ")
                        .append(javaStringLiteral(value)).append(")");
            } else if (method.equals("claimScope")) {
                String entityArg = args.size() >= 3 ? args.get(0).toString() : "";
                String claim = args.size() >= 3 ? literalString(args.get(1)) : null;
                String member = args.size() >= 3 ? methodReferenceName(args.get(2)) : null;
                if (args.size() < 3 || args.size() > 4 || !entityArg.endsWith(".class")
                        || claim == null || claim.isBlank() || member == null)
                    throw new IllegalArgumentException("claimScope requires an entity class, a constant claim name, a direct property reference and an optional constant maximum value count.");
                int maxValues = 64;
                if (args.size() == 4) {
                    if (args.get(3) instanceof LiteralTree literal && literal.getValue() instanceof Integer value && value > 0)
                        maxValues = value;
                    else throw new IllegalArgumentException("claimScope maximum value count must be a positive integer literal.");
                }
                String entity = entityArg.substring(0, entityArg.length() - ".class".length());
                entity = entity.substring(entity.lastIndexOf('.') + 1);
                out.append("\n                .withClaimScope(entityType(entityTypes, ").append(javaStringLiteral(entity)).append("), ")
                        .append(javaStringLiteral(claim.trim())).append(", ").append(javaStringLiteral(semanticMember(member))).append(", ")
                        .append(maxValues).append(")");
            }
        }
        return out.toString();
    }
    /**
     * Extracts the conditions of a capability from the plain chain
     * {@code c -> c.whenEquals(Actor::x, Entity::y).validFor(Duration.ofX(<int literal>)[, "claim"]).requiresEvidence("claim"[, "value"])}.
     * Returns null for {@code c -> c} (no conditions). Anything else throws: silently skipping a condition would widen the capability.
     */
    private static String capabilityConditionJson(String capability, ExpressionTree configure) {
        if (!(configure instanceof LambdaExpressionTree lambda) || lambda.getParameters().size() != 1
                || lambda.getBodyKind() != LambdaExpressionTree.BodyKind.EXPRESSION)
            throw new IllegalArgumentException("Capability '" + capability + "': the condition must be an expression lambda such as c -> c.validFor(...); block bodies and variables are not supported by the AOT processor.");
        String parameter = lambda.getParameters().get(0).getName().toString();
        java.util.ArrayDeque<MethodInvocationTree> chain = new java.util.ArrayDeque<>();
        ExpressionTree current = (ExpressionTree) lambda.getBody();
        while (current instanceof MethodInvocationTree call) {
            chain.addFirst(call);
            if (!(call.getMethodSelect() instanceof MemberSelectTree select))
                throw new IllegalArgumentException("Capability '" + capability + "': unsupported condition expression '" + call + "'.");
            current = select.getExpression();
        }
        if (!(current instanceof IdentifierTree root) || !root.getName().contentEquals(parameter))
            throw new IllegalArgumentException("Capability '" + capability + "': conditions must be chained directly on the lambda parameter '" + parameter + "'.");
        String predicate = null;
        Long maxAgeSeconds = null;
        String authTimeClaim = null;
        java.util.TreeSet<String> evidence = new java.util.TreeSet<>();
        for (MethodInvocationTree call : chain) {
            String method = invocationName(call);
            List<? extends ExpressionTree> args = call.getArguments();
            switch (method) {
                case "whenEquals" -> {
                    if (predicate != null) throw new IllegalArgumentException("Capability '" + capability + "': whenEquals(...) may be declared once per capability.");
                    String actorMember = args.size() == 2 ? methodReferenceName(args.get(0)) : null;
                    String entityMember = args.size() == 2 ? methodReferenceName(args.get(1)) : null;
                    if (actorMember == null || entityMember == null)
                        throw new IllegalArgumentException("Capability '" + capability + "': whenEquals currently supports two direct method references only.");
                    predicate = "{\"kind\":\"equal\",\"left\":{\"kind\":\"actor\",\"name\":" + json(pascal(actorMember)) + "},\"right\":{\"kind\":\"resource\",\"name\":" + json(pascal(entityMember)) + "}}";
                }
                case "validFor" -> {
                    if (maxAgeSeconds != null) throw new IllegalArgumentException("Capability '" + capability + "': validFor(...) may be declared once per capability.");
                    if (args.isEmpty() || args.size() > 2) throw new IllegalArgumentException("Capability '" + capability + "': validFor takes a Duration and optionally an authentication time claim.");
                    maxAgeSeconds = durationSeconds(capability, args.get(0));
                    String claim = args.size() == 2 ? literalString(args.get(1)) : "auth_time";
                    if (claim == null || claim.isBlank()) throw new IllegalArgumentException("Capability '" + capability + "': the authentication time claim must be a non-blank constant string.");
                    authTimeClaim = claim.trim();
                }
                case "requiresEvidence" -> {
                    String claim = args.isEmpty() || args.size() > 2 ? null : literalString(args.get(0));
                    String value = args.size() == 2 ? literalString(args.get(1)) : null;
                    if (claim == null || claim.isBlank() || (args.size() == 2 && value == null))
                        throw new IllegalArgumentException("Capability '" + capability + "': requiresEvidence takes constant string claim and optional value arguments.");
                    evidence.add("{\"claim\":" + json(claim.trim()) + (value == null ? "" : ",\"value\":" + json(value)) + "}");
                }
                case "requiresEvidenceFormat" -> {
                    if (args.isEmpty() || args.size() > 4)
                        throw new IllegalArgumentException("Capability '" + capability + "': requiresEvidenceFormat takes a claim name, a pattern, a minimum and a maximum length.");
                    String claim = literalString(args.get(0));
                    if (claim == null || claim.isBlank())
                        throw new IllegalArgumentException("Capability '" + capability + "': requiresEvidenceFormat needs a constant claim name.");
                    String pattern = null;
                    if (args.size() > 1) {
                        pattern = literalString(args.get(1));
                        if (pattern == null && !(args.get(1) instanceof LiteralTree nil && nil.getValue() == null))
                            throw new IllegalArgumentException("Capability '" + capability + "': requiresEvidenceFormat pattern must be a string literal or null.");
                    }
                    int min = args.size() > 2 ? intLiteral(capability, args.get(2), "minLength") : 1;
                    int max = args.size() > 3 ? intLiteral(capability, args.get(3), "maxLength") : 1024;
                    if (min < 0 || max < min)
                        throw new IllegalArgumentException("Capability '" + capability + "': the length range must satisfy 0 <= minLength <= maxLength.");
                    if (pattern != null) {
                        try { java.util.regex.Pattern.compile(pattern); }
                        catch (java.util.regex.PatternSyntaxException invalid) {
                            throw new IllegalArgumentException("Capability '" + capability + "': invalid evidence pattern: " + invalid.getDescription());
                        }
                    }
                    String item = "{" + json("claim") + ":" + json(claim.trim());
                    if (pattern != null) item += "," + json("pattern") + ":" + json(pattern);
                    item += "," + json("minLength") + ":" + min + "," + json("maxLength") + ":" + max + "}";
                    evidence.add(item);
                }
                default -> throw new IllegalArgumentException("Capability '" + capability + "': unsupported condition '" + method + "'; the AOT processor supports whenEquals, validFor, requiresEvidence and requiresEvidenceFormat.");
            }
        }
        if (predicate == null && maxAgeSeconds == null && evidence.isEmpty()) return null;
        return "{\"capability\":" + json(capability) + (predicate == null ? "" : ",\"predicate\":" + predicate)
                + (maxAgeSeconds == null ? "" : ",\"maxAgeSeconds\":" + maxAgeSeconds + ",\"authTimeClaim\":" + json(authTimeClaim))
                + ",\"evidence\":[" + String.join(",", evidence) + "]}";
    }

    /** Duration.ofSeconds/ofMinutes/ofHours/ofDays with a positive integer literal, as whole seconds. */
    private static long durationSeconds(String capability, ExpressionTree expression) {
        if (expression instanceof MethodInvocationTree call && call.getMethodSelect() instanceof MemberSelectTree select
                && (select.getExpression().toString().equals("Duration") || select.getExpression().toString().equals("java.time.Duration"))
                && call.getArguments().size() == 1 && call.getArguments().get(0) instanceof LiteralTree literal
                && (literal.getValue() instanceof Integer || literal.getValue() instanceof Long)) {
            long amount = ((Number) literal.getValue()).longValue();
            long unit = switch (select.getIdentifier().toString()) {
                case "ofSeconds" -> 1L; case "ofMinutes" -> 60L; case "ofHours" -> 3600L; case "ofDays" -> 86400L;
                default -> 0L;
            };
            if (unit != 0L && amount > 0) return Math.multiplyExact(amount, unit);
        }
        throw new IllegalArgumentException("Capability '" + capability + "': validFor needs Duration.ofSeconds/ofMinutes/ofHours/ofDays with a positive integer literal.");
    }
    private static String pascal(String value) { return value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1); }
    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.append('"').toString();
    }

    private void generateAuthorizationDeclarations(RoundEnvironment roundEnv) {
        for (Element element : roundEnv.getElementsAnnotatedWith(FoundgineAuthorizationDeclaration.class)) {
            if (!(element instanceof TypeElement type)) continue;
            FoundgineAuthorizationDeclaration declaration = type.getAnnotation(FoundgineAuthorizationDeclaration.class);
            String generatedName = declaration.generatedName();
            if (generatedName == null || !generatedName.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "Invalid generated authorization declaration name: " + generatedName, type);
                continue;
            }
            String packageName = elementUtils().getPackageOf(type).getQualifiedName().toString();
            String qualifiedName = packageName.isEmpty() ? generatedName : packageName + "." + generatedName;
            try {
                JavaFileObject file = processingEnv.getFiler().createSourceFile(qualifiedName, type);
                try (Writer writer = file.openWriter()) {
                    if (!packageName.isEmpty()) writer.write("package " + packageName + ";\n\n");
                    writer.write("/** Generated from normalized Foundgine authorization IR. */\n");
                    writer.write("public final class " + generatedName + " {\n");
                    writer.write("    private " + generatedName + "() {}\n");
                    writer.write("    public static final int SCHEMA_VERSION = 1;\n");
                    writer.write("    public static final String JSON = ");
                    writer.write(javaStringLiteral(declaration.json()));
                    writer.write(";\n}\n");
                }
            } catch (IOException ex) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "Authorization declaration generation failed: " + ex.getMessage(), type);
            }
        }
    }

    private static String javaStringLiteral(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> result.append("\\\\");
                case '"' -> result.append("\\\"");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> { if (c < 0x20) result.append(String.format("\\u%04x", (int)c)); else result.append(c); }
            }
        }
        return result.append('"').toString();
    }

    /** Emits direct-construction/direct-access JPA models for public JavaBean entities. */
    private void generateJpaModels(List<TypeElement> entities) throws IOException {
        String packageName = processingEnv.getOptions().getOrDefault("foundgine.generated.package", DEFAULT_PACKAGE);
        JavaFileObject file = processingEnv.getFiler().createSourceFile(packageName + ".GeneratedJpaModels");
        try (Writer writer = file.openWriter()) {
            writer.write("package " + packageName + ";\n\n");
            writer.write("// Generated by FoundgineAotProcessor. DO NOT EDIT.\n");
            writer.write("import java.util.List;\nimport java.util.Map;\n");
            writer.write("import java.util.function.*;\n");
            writer.write("import com.foundgine.providers.storage.orm.jpa.JpaEntityModel;\n\n");
            writer.write("public final class GeneratedJpaModels {\n    private GeneratedJpaModels() {}\n");
            writer.write("    public static List<JpaEntityModel<?>> create() {\n        return List.of(\n");
            List<String> entries = new ArrayList<>();
            for (TypeElement entity : entities) {
                if (entity.getModifiers().contains(Modifier.ABSTRACT)
                        || !hasPublicNoArgConstructor(entity)) continue;
                String type = entity.getQualifiedName().toString();
                List<String> readers = new ArrayList<>();
                List<String> writers = new ArrayList<>();
                for (VariableElement field : allFields(entity)) {
                    String attr = field.getSimpleName().toString();
                    String cap = Character.toUpperCase(attr.charAt(0)) + attr.substring(1);
                    String getter = findPublicGetter(entity, cap);
                    String setter = findPublicSetter(entity, cap);
                    if (getter != null) readers.add("Map.entry(\"" + attr + "\", (java.util.function.Function<" + type + ", Object>)(e -> e." + getter + "()))");
                    if (setter != null) writers.add("Map.entry(\"" + attr + "\", (java.util.function.BiConsumer<" + type + ", Object>)( (e, v) -> e." + setter + "((" + field.asType() + ") v)))");
                }
                String readerMap = readers.isEmpty() ? "Map.of()" : "Map.ofEntries(" + String.join(", ", readers) + ")";
                String writerMap = writers.isEmpty() ? "Map.of()" : "Map.ofEntries(" + String.join(", ", writers) + ")";
                List<String> attributeNames = new ArrayList<>();
                String idAttribute = null;
                boolean multipleIds = false;
                String foundgineKey = null;
                boolean multipleKeys = false;
                for (VariableElement field : allFields(entity)) {
                    attributeNames.add("\"" + field.getSimpleName() + "\"");
                    if (isJpaId(field)) {
                        if (idAttribute == null) idAttribute = field.getSimpleName().toString();
                        else multipleIds = true;
                    }
                    if (isFoundgineKey(field)) {
                        if (foundgineKey == null) foundgineKey = field.getSimpleName().toString();
                        else multipleKeys = true;
                    }
                }
                // A JPA identifier wins; an entity without JPA id annotations falls back to its Foundgine primary key.
                if (idAttribute == null && !multipleKeys) idAttribute = foundgineKey;
                String attributeSet = attributeNames.isEmpty() ? "java.util.Set.<String>of()"
                        : "java.util.Set.of(" + String.join(", ", attributeNames) + ")";
                String idLiteral = idAttribute == null || multipleIds ? "null" : "\"" + idAttribute + "\"";
                entries.add("            new JpaEntityModel<>(" + type + ".class, " + type + "::new, " + readerMap + ", " + writerMap
                        + ", " + attributeSet + ", " + idLiteral + ")");
            }
            writer.write(String.join(",\n", entries));
            writer.write("\n        );\n    }\n}\n");
        }
    }

    private boolean isFoundgineKey(VariableElement field) {
        var annotation = field.getAnnotation(com.foundgine.providers.aot.FoundgineField.class);
        return annotation != null && annotation.isPrimaryKey();
    }

    private boolean isJpaId(VariableElement field) {
        for (var mirror : field.getAnnotationMirrors()) {
            String n = ((TypeElement) mirror.getAnnotationType().asElement()).getQualifiedName().toString();
            if (n.equals("jakarta.persistence.Id") || n.equals("jakarta.persistence.EmbeddedId")) return true;
        }
        return false;
    }

    /** Semantic entity name backed by a persistence class: explicit, then {@code @FoundgineEntity}, then name sans "Entity". */
    private String ormEntityName(TypeElement entity) {
        var orm = entity.getAnnotation(com.foundgine.providers.aot.FoundgineOrmEntity.class);
        if (orm != null && !orm.entity().isBlank()) return orm.entity();
        FoundgineEntity semantic = entity.getAnnotation(FoundgineEntity.class);
        if (semantic != null && semantic.name() != null && !semantic.name().isBlank()) return semantic.name();
        String simple = entity.getSimpleName().toString();
        return simple.length() > 6 && simple.endsWith("Entity") ? simple.substring(0, simple.length() - 6) : simple;
    }

    /** Emits {@code GeneratedOrmMaps}: semantic entity name -> persistence class, plus the generated models. */
    private void generateOrmMaps(List<TypeElement> entities) throws IOException {
        String packageName = processingEnv.getOptions().getOrDefault("foundgine.generated.package", DEFAULT_PACKAGE);
        java.util.TreeMap<String, String> byName = new java.util.TreeMap<>();
        for (TypeElement entity : entities) {
            String name = ormEntityName(entity);
            String type = entity.getQualifiedName().toString();
            String previous = byName.put(name, type);
            if (previous != null && !previous.equals(type)) {
                throw new IllegalStateException("Semantic entity '" + name + "' is backed by both " + previous + " and " + type + ".");
            }
        }
        JavaFileObject file = processingEnv.getFiler().createSourceFile(packageName + ".GeneratedOrmMaps");
        try (Writer writer = file.openWriter()) {
            writer.write("package " + packageName + ";\n\n// Generated by FoundgineAotProcessor. DO NOT EDIT.\nimport java.util.Map;\n\n");
            writer.write("public final class GeneratedOrmMaps {\n    private GeneratedOrmMaps() {}\n\n");
            writer.write("    /** Semantic entity name -> persistence class. */\n");
            writer.write("    public static Map<String, Class<?>> entityTypes() {\n");
            if (byName.isEmpty()) writer.write("        return Map.of();\n");
            else {
                List<String> rows = new ArrayList<>();
                byName.forEach((n, t) -> rows.add("            Map.entry(\"" + n + "\", " + t + ".class)"));
                writer.write("        return Map.ofEntries(\n" + String.join(",\n", rows) + "\n        );\n");
            }
            writer.write("    }\n\n    /** Compile-time direct-access models for the mapped persistence classes. */\n");
            writer.write("    public static java.util.List<com.foundgine.providers.storage.orm.jpa.JpaEntityModel<?>> models() {\n");
            writer.write("        return GeneratedJpaModels.create();\n    }\n}\n");
        }
    }

    private boolean hasPublicNoArgConstructor(TypeElement entity) {
        if (!entity.getModifiers().contains(Modifier.PUBLIC)) return false;
        for (Element element : entity.getEnclosedElements()) {
            if (element.getKind() == ElementKind.CONSTRUCTOR) {
                javax.lang.model.element.ExecutableElement ctor = (javax.lang.model.element.ExecutableElement) element;
                if (ctor.getParameters().isEmpty() && ctor.getModifiers().contains(Modifier.PUBLIC)) return true;
            }
        }
        // An implicit constructor is public only when the class itself is public and declares no constructor.
        return entity.getEnclosedElements().stream().noneMatch(e -> e.getKind() == ElementKind.CONSTRUCTOR)
                && entity.getModifiers().contains(Modifier.PUBLIC);
    }

    private String findPublicGetter(TypeElement entity, String cap) {
        for (Element element : elementUtils().getAllMembers(entity)) {
            if (element.getKind() != ElementKind.METHOD || !element.getModifiers().contains(Modifier.PUBLIC)) continue;
            javax.lang.model.element.ExecutableElement method = (javax.lang.model.element.ExecutableElement) element;
            String name = method.getSimpleName().toString();
            if ((name.equals("get" + cap) || name.equals("is" + cap)) && method.getParameters().isEmpty()
                    && method.getReturnType().getKind() != TypeKind.VOID) return name;
        }
        return null;
    }

    private String findPublicSetter(TypeElement entity, String cap) {
        for (Element element : elementUtils().getAllMembers(entity)) {
            if (element.getKind() != ElementKind.METHOD || !element.getModifiers().contains(Modifier.PUBLIC)) continue;
            javax.lang.model.element.ExecutableElement method = (javax.lang.model.element.ExecutableElement) element;
            if (method.getSimpleName().contentEquals("set" + cap) && method.getParameters().size() == 1) return "set" + cap;
        }
        return null;
    }

    /*
     * -------------------------------------------------------------------------
     * Validation
     * -------------------------------------------------------------------------
     */

    private void validateEntities(List<TypeElement> entities) {

        for (TypeElement entity : entities) {
            validatePrimaryKeyShape(entity);
            validateRelationships(entity);
            validateTemporalField(entity);
        }
    }

    /**
     * The Java metadata model currently exposes one scalar ColumnReference for the primary key.
     *
     * <p>An entity is allowed to have no primary key. In that case the generated EntityMetadata
     * receives null for its primary key.
     */
    private void validatePrimaryKeyShape(TypeElement entity) {

        List<VariableElement> primaryKeys = primaryKeyFields(allFields(entity));

        if (primaryKeys.size() <= 1) {
            return;
        }

        throw new IllegalStateException(
                "Entity '"
                        + entityName(entity)
                        + "' declares "
                        + primaryKeys.size()
                        + " primary-key fields, but the current "
                        + "Java EntityMetadata API supports only a "
                        + "single primary-key ColumnReference.");
    }

    private void validateRelationships(TypeElement entity) {

        for (VariableElement field : allFields(entity)) {

            FoundgineRelationship relationship = field.getAnnotation(FoundgineRelationship.class);

            if (relationship == null) {
                continue;
            }

            TypeElement target = relationshipTarget(field);

            if (target == null) {
                throw new IllegalStateException(
                        "Relationship '"
                                + field.getSimpleName()
                                + "' on "
                                + entityName(entity)
                                + " has no resolvable target type.");
            }

            columnId(entity, relationship.principalKey());

            columnId(target, relationship.foreignKey());
        }
    }

    private void validateTemporalField(TypeElement entity) {

        FoundgineEvent event = entity.getAnnotation(FoundgineEvent.class);

        if (event == null) {
            return;
        }

        String requested = event.occurredAtField();

        /*
         * No explicit temporal field is a valid state.
         *
         * Do not assume an OccurredAt field.
         * The generated temporal metadata will be null.
         */
        if (requested == null || requested.isBlank()) {
            return;
        }

        VariableElement field = findField(entity, requested);

        if (field == null) {
            throw new IllegalStateException(
                    "Event entity '"
                            + entityName(entity)
                            + "' has no field corresponding to "
                            + "occurredAtField '"
                            + requested
                            + "'.");
        }
    }

    /*
     * -------------------------------------------------------------------------
     * Generation
     * -------------------------------------------------------------------------
     */

    private void generate(List<TypeElement> entities) throws IOException {

        String packageName =
                processingEnv
                        .getOptions()
                        .getOrDefault("foundgine.generated.package", DEFAULT_PACKAGE);

        String className =
                processingEnv.getOptions().getOrDefault("foundgine.generated.name", DEFAULT_NAME);

        JavaFileObject file =
                processingEnv.getFiler().createSourceFile(packageName + "." + className);

        try (Writer writer = file.openWriter()) {

            writer.write("package " + packageName + ";\n\n");

            writer.write("// Generated by FoundgineAotProcessor. " + "DO NOT EDIT.\n\n");

            writer.write("import java.util.List;\n");

            writer.write("import com.foundgine.core.abstractions.*;\n");

            writer.write("import com.foundgine.core.semantic.metadata.*;\n\n");

            writer.write("public final class " + className + " {\n\n");

            writer.write("    private " + className + "() {}\n\n");

            writer.write("    public static MetadataRegistry build() {\n");

            writer.write("        MetadataRegistry registry = " + "new MetadataRegistry();\n\n");

            for (TypeElement entity : entities) {
                emitEntity(writer, entity);
            }

            for (TypeElement entity : entities) {
                emitRelationships(writer, entity);
            }

            writer.write("        return registry;\n");

            writer.write("    }\n");

            writer.write("}\n");
        }
    }

    private void emitEntity(Writer writer, TypeElement entity) throws IOException {

        String name = entityName(entity);

        long id = entityId(entity);

        List<VariableElement> fields = allFields(entity);

        writer.write("        registry.register(new EntityMetadata(\n");

        writer.write("                new EntityId(" + idLiteral(id) + "L),\n");

        writer.write("                \"" + escape(name) + "\",\n");

        emitColumns(writer, entity, fields);

        writer.write("                \"" + escape(name) + "\",\n");

        emitFields(writer, entity, fields);

        writer.write("                " + primaryKeyReference(entity, fields) + ",\n");

        writer.write("                " + entity.getQualifiedName() + ".class,\n");

        boolean event = entity.getAnnotation(FoundgineEvent.class) != null;

        writer.write("                " + event + ",\n");

        writer.write("                " + temporalColumnReference(entity, fields) + ",\n");

        writer.write("                " + aliasList(entity) + "\n");

        writer.write("        ));\n\n");
    }

    private void emitColumns(Writer writer, TypeElement entity, List<VariableElement> fields)
            throws IOException {

        writer.write("                List.of(\n");

        for (int i = 0; i < fields.size(); i++) {

            VariableElement field = fields.get(i);

            if (i > 0) {
                writer.write(",\n");
            }

            long columnId = columnId(entity, field);

            writer.write(
                    "                        new ColumnMetadata(\n"
                            + "                                new ColumnId("
                            + idLiteral(columnId)
                            + "L),\n"
                            + "                                \""
                            + escape(fieldName(field))
                            + "\",\n"
                            + "                                \""
                            + escape(storageColumnName(field))
                            + "\"\n"
                            + "                        )");
        }

        writer.write("\n" + "                ),\n");
    }

    private void emitFields(Writer writer, TypeElement entity, List<VariableElement> fields)
            throws IOException {

        writer.write("                List.of(\n");

        for (int i = 0; i < fields.size(); i++) {

            VariableElement field = fields.get(i);

            if (i > 0) {
                writer.write(",\n");
            }

            long fieldId = fieldId(entity, field);

            long columnId = columnId(entity, field);

            writer.write(
                    "                        new FieldMetadata(\n"
                            + "                                new FieldId("
                            + idLiteral(fieldId)
                            + "L),\n"
                            + "                                \""
                            + escape(semanticFieldName(field))
                            + "\",\n"
                            + "                                "
                            + typeLiteral(field.asType())
                            + ",\n"
                            + "                                new ColumnReference(\n"
                            + "                                        new EntityId("
                            + idLiteral(entityId(entity))
                            + "L),\n"
                            + "                                        new ColumnId("
                            + idLiteral(columnId)
                            + "L)\n"
                            + "                                ),\n"
                            + "                                "
                            + stringOrNull(dimension(field))
                            + ",\n"
                            + "                                "
                            + isIndexed(field)
                            + ",\n"
                            + "                                "
                            + aliasList(field)
                            + "\n"
                            + "                        )");
        }

        writer.write("\n" + "                ),\n");
    }

    /*
     * -------------------------------------------------------------------------
     * Primary key
     * -------------------------------------------------------------------------
     */

    private String primaryKeyReference(TypeElement entity, List<VariableElement> fields) {

        List<VariableElement> primaryKeys = primaryKeyFields(fields);

        if (primaryKeys.isEmpty()) {
            /*
             * No PK is a valid metadata state.
             */
            return "null";
        }

        if (primaryKeys.size() > 1) {

            throw new IllegalStateException(
                    "Entity '"
                            + entityName(entity)
                            + "' declares a composite primary key, "
                            + "but EntityMetadata currently supports "
                            + "only one ColumnReference.");
        }

        VariableElement primaryKey = primaryKeys.get(0);

        long entityId = entityId(entity);

        long columnId = columnId(entity, primaryKey);

        return "new ColumnReference(\n"
                + "                        new EntityId("
                + idLiteral(entityId)
                + "L),\n"
                + "                        new ColumnId("
                + idLiteral(columnId)
                + "L)\n"
                + "                )";
    }

    private List<VariableElement> primaryKeyFields(List<VariableElement> fields) {

        List<VariableElement> explicit = new ArrayList<>();

        for (VariableElement field : fields) {
            FoundgineField annotation = field.getAnnotation(FoundgineField.class);

            if (annotation != null && annotation.isPrimaryKey()) {

                explicit.add(field);
            }
        }

        /*
         * Explicit primary-key declarations always win.
         *
         * If none is declared, preserve the conventional
         * Foundgine entity identity rule: a field named
         * "id" is the implicit primary key.
         */
        if (!explicit.isEmpty()) {
            return explicit;
        }

        for (VariableElement field : fields) {
            if (fieldName(field).equalsIgnoreCase("id")) {
                return List.of(field);
            }
        }

        return List.of();
    }

    /*
     * -------------------------------------------------------------------------
     * Temporal metadata
     * -------------------------------------------------------------------------
     */

    private String temporalColumnReference(TypeElement entity, List<VariableElement> fields) {

        FoundgineEvent event = entity.getAnnotation(FoundgineEvent.class);

        if (event == null) {
            return "null";
        }

        String requested = event.occurredAtField();

        /*
         * No explicit temporal field means that temporal metadata is
         * unspecified. Do not invent an OccurredAt field.
         */
        if (requested == null || requested.isBlank()) {
            return "null";
        }

        VariableElement field = findField(entity, requested);

        if (field == null) {

            throw new IllegalStateException(
                    "Event entity '"
                            + entityName(entity)
                            + "' has no field corresponding to "
                            + "occurredAtField '"
                            + requested
                            + "'.");
        }

        long columnId = columnId(entity, field);

        return "new ColumnReference(\n"
                + "                        new EntityId("
                + idLiteral(entityId(entity))
                + "L),\n"
                + "                        new ColumnId("
                + idLiteral(columnId)
                + "L)\n"
                + "                )";
    }

    /*
     * -------------------------------------------------------------------------
     * Relationships
     * -------------------------------------------------------------------------
     */

    private void emitRelationships(Writer writer, TypeElement entity) throws IOException {

        for (VariableElement field : allFields(entity)) {

            FoundgineRelationship relationship = field.getAnnotation(FoundgineRelationship.class);

            if (relationship == null) {
                continue;
            }

            TypeElement target = relationshipTarget(field);

            if (target == null) {

                throw new IllegalStateException(
                        "Relationship '"
                                + field.getSimpleName()
                                + "' on "
                                + entityName(entity)
                                + " has no resolvable target.");
            }

            String relationshipName =
                    relationship.name() == null || relationship.name().isBlank()
                            ? field.getSimpleName().toString()
                            : relationship.name();

            long relationshipId =
                    relationship.id() != 0
                            ? GeneratorSemanticIdentity.validateExplicitId(
                                    relationship.id(), "relationship")
                            : GeneratorSemanticIdentity.hash(
                                    GeneratorSemanticIdentity.relationshipKey(
                                            entityName(entity), relationshipName));

            long sourceColumn = columnId(entity, relationship.principalKey());

            long targetColumn = columnId(target, relationship.foreignKey());

            boolean isCollection = isEntityOwnPrimaryKey(entity, relationship.principalKey());

            writer.write(
                    "        registry.register(\n"
                            + "                new RelationshipMetadata(\n"
                            + "                        new RelationshipId("
                            + idLiteral(relationshipId)
                            + "L),\n"
                            + "                        new EntityId("
                            + idLiteral(entityId(entity))
                            + "L),\n"
                            + "                        new EntityId("
                            + idLiteral(entityId(target))
                            + "L),\n"
                            + "                        \""
                            + escape(relationshipName)
                            + "\",\n"
                            + "                        new ColumnReference(\n"
                            + "                                new EntityId("
                            + idLiteral(entityId(entity))
                            + "L),\n"
                            + "                                new ColumnId("
                            + idLiteral(sourceColumn)
                            + "L)\n"
                            + "                        ),\n"
                            + "                        new ColumnReference(\n"
                            + "                                new EntityId("
                            + idLiteral(entityId(target))
                            + "L),\n"
                            + "                                new ColumnId("
                            + idLiteral(targetColumn)
                            + "L)\n"
                            + "                        ),\n"
                            + "                        "
                            + isCollection
                            + ",\n"
                            + "                        "
                            + aliasList(field)
                            + "\n"
                            + "                )\n"
                            + "        );\n\n");
        }
    }

    /**
     * Determines whether a relationship is to-many (MANY) or to-one (ONE).
     *
     * <p>Java has no equivalent of the C# generator's ability to inspect whether the declared
     * property type is a collection expression, so an equivalent structural signal is used instead:
     * a relationship is MANY if and only if its principal-key column (the source-side column the
     * relationship is declared on) is the source entity's own primary key. Otherwise the
     * relationship is ONE. This mirrors standard FK semantics: the "one" side of a one-to-many
     * relationship is keyed by its own primary key, while the "many" side merely holds a foreign
     * key.
     */
    private boolean isEntityOwnPrimaryKey(TypeElement entity, String principalKeyFieldName) {

        VariableElement principalKeyField = findField(entity, principalKeyFieldName);

        if (principalKeyField == null) {
            return true;
        }

        List<VariableElement> primaryKeys = primaryKeyFields(allFields(entity));

        for (VariableElement primaryKey : primaryKeys) {
            if (primaryKey.equals(principalKeyField)) {
                return true;
            }
        }

        return false;
    }

    /*
     * -------------------------------------------------------------------------
     * Relationship target resolution
     * -------------------------------------------------------------------------
     */

    private TypeElement relationshipTarget(VariableElement field) {

        for (var mirror : field.getAnnotationMirrors()) {

            Element annotationElement = mirror.getAnnotationType().asElement();

            if (!(annotationElement instanceof TypeElement annotationType)) {
                continue;
            }

            if (!annotationType
                    .getQualifiedName()
                    .contentEquals(FoundgineRelationship.class.getName())) {
                continue;
            }

            for (Map.Entry<
                            ? extends javax.lang.model.element.ExecutableElement,
                            ? extends javax.lang.model.element.AnnotationValue>
                    entry : mirror.getElementValues().entrySet()) {

                if (!entry.getKey().getSimpleName().contentEquals("target")) {
                    continue;
                }

                Object value = entry.getValue().getValue();

                if (value instanceof TypeMirror mirrorType
                        && mirrorType.getKind() == TypeKind.DECLARED) {

                    Element target = typeUtils().asElement(mirrorType);

                    if (target instanceof TypeElement targetType) {
                        return targetType;
                    }
                }
            }
        }

        return null;
    }

    /*
     * -------------------------------------------------------------------------
     * Field discovery
     * -------------------------------------------------------------------------
     */

    /**
     * Returns instance fields from the entity hierarchy.
     *
     * <p>Derived declarations win when a field name is hidden by a subclass. The resulting
     * collection is deterministic.
     */
    private List<VariableElement> allFields(TypeElement entity) {

        Map<String, VariableElement> fields = new LinkedHashMap<>();

        TypeElement current = entity;

        while (current != null) {

            for (Element member : current.getEnclosedElements()) {

                if (member.getKind() != ElementKind.FIELD) {
                    continue;
                }

                if (member.getModifiers().contains(Modifier.STATIC)) {
                    continue;
                }

                VariableElement field = (VariableElement) member;

                fields.putIfAbsent(field.getSimpleName().toString(), field);
            }

            TypeMirror superclass = current.getSuperclass();

            if (superclass == null || superclass.getKind() == TypeKind.NONE) {
                break;
            }

            Element parentElement = typeUtils().asElement(superclass);

            if (!(parentElement instanceof TypeElement parent)) {
                break;
            }

            current = parent;
        }

        List<VariableElement> result = new ArrayList<>(fields.values());

        result.sort(
                Comparator.comparing(this::fieldName)
                        .thenComparing(field -> field.getSimpleName().toString()));

        return result;
    }

    private VariableElement findField(TypeElement entity, String requested) {

        for (VariableElement field : allFields(entity)) {

            if (fieldName(field).equalsIgnoreCase(requested)
                    || field.getSimpleName().toString().equalsIgnoreCase(requested)) {

                return field;
            }
        }

        return null;
    }

    /*
     * -------------------------------------------------------------------------
     * Canonical column identity
     * -------------------------------------------------------------------------
     */

    private long columnId(TypeElement entity, VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        if (annotation != null && annotation.columnId() != 0) {

            return GeneratorSemanticIdentity.validateExplicitId(annotation.columnId(), "column");
        }

        return GeneratorSemanticIdentity.hash(
                GeneratorSemanticIdentity.columnKey(entityName(entity), storageColumnName(field)));
    }

    private long columnId(TypeElement entity, String requestedFieldName) {

        if (requestedFieldName == null || requestedFieldName.isBlank()) {

            throw new IllegalArgumentException(
                    "Relationship column name cannot be null "
                            + "or blank on "
                            + entityName(entity));
        }

        VariableElement field = findField(entity, requestedFieldName);

        if (field == null) {

            throw new IllegalArgumentException(
                    "Unknown relationship column '"
                            + requestedFieldName
                            + "' on "
                            + entityName(entity));
        }

        return columnId(entity, field);
    }

    private String storageColumnName(VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        if (annotation == null
                || annotation.storageName() == null
                || annotation.storageName().isBlank()) {

            return fieldName(field);
        }

        return annotation.storageName();
    }

    /*
     * -------------------------------------------------------------------------
     * Semantic identities
     * -------------------------------------------------------------------------
     */

    private long entityId(TypeElement entity) {

        FoundgineEntity annotation = entity.getAnnotation(FoundgineEntity.class);

        if (annotation != null && annotation.id() != 0) {

            return GeneratorSemanticIdentity.validateExplicitId(annotation.id(), "entity");
        }

        return GeneratorSemanticIdentity.hash(
                GeneratorSemanticIdentity.entityKey(entityName(entity)));
    }

    private long fieldId(TypeElement entity, VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        if (annotation != null && annotation.id() != 0) {

            return GeneratorSemanticIdentity.validateExplicitId(annotation.id(), "field");
        }

        return GeneratorSemanticIdentity.hash(
                GeneratorSemanticIdentity.fieldKey(entityName(entity), semanticFieldName(field)));
    }

    /*
     * -------------------------------------------------------------------------
     * Annotation helpers
     * -------------------------------------------------------------------------
     */

    private String entityName(TypeElement entity) {

        FoundgineEntity annotation = entity.getAnnotation(FoundgineEntity.class);

        if (annotation == null || annotation.name() == null || annotation.name().isBlank()) {

            return entity.getSimpleName().toString();
        }

        return annotation.name();
    }

    private String fieldName(VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        if (annotation == null || annotation.name() == null || annotation.name().isBlank()) {

            return field.getSimpleName().toString();
        }

        return annotation.name();
    }

    /*
     * The semantic field name exposed on FieldMetadata (and used to derive
     * the field's stable identity hash) must match the PascalCase convention
     * that C#'s reflection-based property names produce by default, and that
     * hand-authored overlays (e.g. ManualSupplyChainSemanticModel) already
     * assume via FieldId.create(entity, "PascalCaseName"). Java record
     * component names are idiomatically camelCase, so - unless an explicit
     * @FoundgineField(name=...) override is given - capitalize the first
     * letter here. This is intentionally distinct from fieldName(), which
     * continues to back storageColumnName()'s default and therefore leaves
     * physical/storage naming untouched.
     */
    private String semanticFieldName(VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        if (annotation != null && annotation.name() != null && !annotation.name().isBlank()) {

            return annotation.name();
        }

        return capitalize(field.getSimpleName().toString());
    }

    private String capitalize(String value) {

        if (value == null || value.isEmpty()) {
            return value;
        }

        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private boolean isIndexed(VariableElement field) {

        FoundgineField annotation = field.getAnnotation(FoundgineField.class);

        return annotation != null && annotation.index();
    }

    private String dimension(VariableElement field) {

        /*
         * Resolve the annotation through the element rather than attempting
         * runtime reflection. The actual enum/string representation is
         * preserved by the annotation value.
         */

        var annotation =
                field.getAnnotation(com.foundgine.providers.aot.FoundgineSemanticDimension.class);

        if (annotation == null) {
            return null;
        }

        return annotation.value();
    }

    private String aliasList(Element element) {

        FoundgineAlias[] aliases = element.getAnnotationsByType(FoundgineAlias.class);

        if (aliases == null || aliases.length == 0) {

            return "List.of()";
        }

        StringBuilder result = new StringBuilder("List.of(");

        for (int i = 0; i < aliases.length; i++) {

            if (i > 0) {
                result.append(", ");
            }

            FoundgineAlias alias = aliases[i];

            result.append("new AliasDeclaration(\"")
                    .append(escape(alias.value()))
                    .append("\", ")
                    .append(alias.weight())
                    .append(")");
        }

        result.append(")");

        return result.toString();
    }

    /*
     * -------------------------------------------------------------------------
     * Java source helpers
     * -------------------------------------------------------------------------
     */

    private String typeLiteral(TypeMirror type) {

        TypeMirror erased = typeUtils().erasure(type);

        return erased.toString() + ".class";
    }

    private String stringOrNull(String value) {

        if (value == null) {
            return "null";
        }

        return "\"" + escape(value) + "\"";
    }

    private String idLiteral(long value) {

        return Long.toString(value);
    }

    private String escape(String value) {

        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
