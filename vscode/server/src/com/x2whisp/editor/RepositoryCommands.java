/*
 * Copyright 2026 Michael Feldmeier
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.x2whisp.editor;

import com.x2whisp.processor.RepositoryModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.ls.core.internal.IDelegateCommandHandler;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.lsp4j.Location;

/** Entry point for the VS Code completion, hover and definition providers. */
public final class RepositoryCommands implements IDelegateCommandHandler {
    private record Cached(long created, RepositoryModel model) {}

    private final Map<String, Cached> cache = new LinkedHashMap<>();

    @Override
    public Object executeCommand(String command, List<Object> arguments, IProgressMonitor monitor) throws Exception {
        var unit = JDTUtils.resolveCompilationUnit((String) arguments.getFirst());
        if (unit == null || unit.getJavaProject().findType("com.x2whisp.BetterRepository") == null) {
            return null;
        }
        int offset = ((Number) arguments.get(1)).intValue();
        var type = Bindings.receiver(unit, offset, monitor);
        if (type == null || type.isBinary() || !ProjectModel.annotated(type, "BetterRepository")) {
            return null;
        }
        var model = resolve(type, monitor);
        if (model == null) {
            return null;
        }
        var locations = new LinkedHashMap<String, List<Location>>();
        String method = arguments.size() > 2 ? (String) arguments.get(2) : "";
        for (var signature : model.methods()) {
            if (signature.name().equals(method) && !locations.containsKey(method)) {
                locations.put(method, definitions(type, signature.properties()));
            }
        }
        return Map.of("type", model.type(), "entity", model.entity(), "methods", model.methods(),
                "locations", locations);
    }

    private synchronized RepositoryModel resolve(IType type, IProgressMonitor monitor) throws Exception {
        String key = type.getHandleIdentifier();
        var entry = cache.get(key);
        if (entry != null && System.nanoTime() - entry.created() < 3_000_000_000L) {
            return entry.model();
        }
        for (var result : ProjectModel.read(type.getJavaProject(), type, monitor).entries()) {
            if (result.type().equals(type)) {
                cache.put(key, new Cached(System.nanoTime(), result.model()));
                if (cache.size() > 64) {
                    cache.remove(cache.keySet().iterator().next());
                }
                return result.model();
            }
        }
        return null;
    }

    private static List<Location> definitions(IType type, List<RepositoryModel.Property> properties)
            throws JavaModelException {
        var result = new ArrayList<Location>();
        for (var property : properties.reversed()) {
            var owner = type.getJavaProject().findType(property.owner());
            if (owner == null || owner.isBinary()) {
                continue;
            }
            var field = owner.getField(property.member());
            var member = field.exists() ? field.getNameRange() : owner.getMethod(property.member(), new String[0]).getNameRange();
            var source = owner.getCompilationUnit();
            result.add(new Location(JDTUtils.toURI(source), JDTUtils.toRange(source, member.getOffset(), member.getLength())));
        }
        return result;
    }
}
