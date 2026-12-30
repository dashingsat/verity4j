package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.annotation.Domain;
import io.verifiedworkflow.core.annotation.Range;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Deterministic finite domain enumerator for {@code @Action} method parameters.
 */
public final class DomainEnumerator {

    private DomainEnumerator() {}

    /**
     * Enumerates the deterministic Cartesian product of all parameter domains beyond
     * the first (state) parameter of an {@code @Action} method.
     *
     * @param actionMethod the reflected {@code @Action} method
     * @return immutable list of argument tuples (one empty tuple for zero-extra-arg actions)
     * @throws IllegalArgumentException if any parameter lacks a valid finite domain
     */
    public static List<List<Object>> enumerate(Method actionMethod) {
        if (actionMethod == null) {
            throw new IllegalArgumentException("actionMethod must not be null");
        }
        Parameter[] params = actionMethod.getParameters();
        if (params.length < 1) {
            throw new IllegalArgumentException(
                    "Action method '" + actionMethod.getName() + "' must accept at least the workflow state parameter");
        }
        if (params.length == 1) {
            return List.of(List.of());
        }

        List<List<Object>> domains = new ArrayList<>(params.length - 1);
        for (int i = 1; i < params.length; i++) {
            domains.add(enumerateParameter(actionMethod.getName(), params[i], i));
        }

        List<List<Object>> product = List.of(List.of());
        for (List<Object> domainValues : domains) {
            List<List<Object>> next = new ArrayList<>(product.size() * domainValues.size());
            for (List<Object> prefix : product) {
                for (Object val : domainValues) {
                    List<Object> tuple = new ArrayList<>(prefix.size() + 1);
                    tuple.addAll(prefix);
                    tuple.add(val);
                    next.add(List.copyOf(tuple));
                }
            }
            product = next;
        }
        return List.copyOf(product);
    }

    private static List<Object> enumerateParameter(String actionName, Parameter param, int index) {
        Class<?> type = param.getType();
        String paramDesc = param.getName() + " (arg" + index + ", type " + type.getSimpleName() + ")";

        if (type.isEnum()) {
            Object[] constants = type.getEnumConstants();
            if (constants == null || constants.length == 0) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc + " has an empty enum domain");
            }
            return List.copyOf(Arrays.asList(constants));
        }

        if (type == boolean.class || type == Boolean.class) {
            return List.of(Boolean.FALSE, Boolean.TRUE);
        }

        if (param.isAnnotationPresent(Range.class)) {
            if (type != int.class && type != Integer.class) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc
                                + " uses @Range on unsupported type " + type.getName());
            }
            Range range = param.getAnnotation(Range.class);
            if (range.min() > range.max()) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc
                                + " has invalid @Range(min=" + range.min() + ", max=" + range.max() + "): min > max");
            }
            long count = (long) range.max() - (long) range.min() + 1L;
            if (count > 100_000L) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc
                                + " has excessively large @Range of size " + count);
            }
            List<Object> values = new ArrayList<>((int) count);
            for (long v = range.min(); v <= range.max(); v++) {
                values.add((int) v);
            }
            return List.copyOf(values);
        }

        if (param.isAnnotationPresent(Domain.class)) {
            if (type != String.class) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc
                                + " uses @Domain on unsupported type " + type.getName());
            }
            Domain domain = param.getAnnotation(Domain.class);
            String[] values = domain.value();
            if (values == null || values.length == 0) {
                throw new IllegalArgumentException(
                        "Action '" + actionName + "' parameter " + paramDesc
                                + " has empty @Domain({}) annotation");
            }
            return List.copyOf(Arrays.asList(values));
        }

        throw new IllegalArgumentException(
                "Action '" + actionName + "' parameter " + paramDesc
                        + " is not finitely enumerable (expected Enum, boolean/Boolean, @Range int/Integer, or @Domain String)");
    }
}
