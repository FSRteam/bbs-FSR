package mchorse.bbs_mod.plugin.manager;

import mchorse.bbs_mod.api.plugin.BBSPluginDescriptor;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves validated manifest dependencies without linking plugin classloaders. */
final class PluginDependencies
{
    private PluginDependencies() {}

    /** Check both sides of a replacement before starting the candidate. */
    static String problem(BBSPluginDescriptor candidate, Map<String, BBSPluginDescriptor> active)
    {
        for (String dependency : candidate.dependencies())
        {
            BBSPluginDescriptor provider = active.get(idOf(dependency));

            if (provider == null)
            {
                return candidate.id() + " requires missing plugin " + dependency;
            }

            if (!matches(dependency, provider.version()))
            {
                return candidate.id() + " requires " + dependency + " but active version is " + provider.version();
            }
        }

        for (BBSPluginDescriptor consumer : active.values())
        {
            for (String dependency : consumer.dependencies())
            {
                if (idOf(dependency).equals(candidate.id()) && !matches(dependency, candidate.version()))
                {
                    return consumer.id() + " requires " + dependency + " but proposed version is " + candidate.version();
                }
            }
        }

        Map<String, BBSPluginDescriptor> proposed = new HashMap<>(active);
        proposed.put(candidate.id(), candidate);

        return cycleProblem(candidate.id(), proposed);
    }

    static String removalProblem(String id, Map<String, BBSPluginDescriptor> active)
    {
        for (BBSPluginDescriptor consumer : active.values())
        {
            for (String dependency : consumer.dependencies())
            {
                if (idOf(dependency).equals(id))
                {
                    return id + " is required by " + consumer.id();
                }
            }
        }

        return null;
    }

    /** Include cyclic entries so every installed plugin gets its own diagnostic. */
    static List<String> order(Map<String, BBSPluginDescriptor> descriptors)
    {
        List<String> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();

        for (String id : descriptors.keySet())
        {
            visit(id, descriptors, visited, ordered);
        }

        return ordered;
    }

    private static void visit(String id, Map<String, BBSPluginDescriptor> descriptors, Set<String> visited, List<String> ordered)
    {
        BBSPluginDescriptor descriptor = descriptors.get(id);

        if (descriptor != null && visited.add(id))
        {
            for (String dependency : descriptor.dependencies())
            {
                visit(idOf(dependency), descriptors, visited, ordered);
            }

            ordered.add(id);
        }
    }

    static String cycleProblem(String id, Map<String, BBSPluginDescriptor> descriptors)
    {
        List<String> path = new ArrayList<>();

        if (findCycle(id, descriptors, new HashSet<>(), path))
        {
            return "Dependency cycle " + String.join(" -> ", path);
        }

        return null;
    }

    private static boolean findCycle(String id, Map<String, BBSPluginDescriptor> descriptors, Set<String> visited, List<String> path)
    {
        if (!path.isEmpty() && id.equals(path.getFirst()))
        {
            path.add(id);
            return true;
        }

        BBSPluginDescriptor descriptor = descriptors.get(id);

        if (descriptor != null && visited.add(id))
        {
            path.add(id);

            for (String dependency : descriptor.dependencies())
            {
                if (findCycle(idOf(dependency), descriptors, visited, path))
                {
                    return true;
                }
            }

            path.removeLast();
        }

        return false;
    }

    private static String idOf(String dependency)
    {
        int at = dependency.indexOf('@');

        return at < 0 ? dependency : dependency.substring(0, at);
    }

    /** The artifact validator already restricts constraints to an exact numeric version or a bounded interval. */
    private static boolean matches(String dependency, String version)
    {
        int at = dependency.indexOf('@');

        if (at < 0)
        {
            return true;
        }

        String range = dependency.substring(at + 1);
        int comma = range.indexOf(',');

        if (comma < 0)
        {
            return compare(version, range) == 0;
        }

        int lower = compare(version, range.substring(1, comma).trim());
        int upper = compare(version, range.substring(comma + 1, range.length() - 1).trim());

        return (lower > 0 || lower == 0 && range.startsWith("["))
            && (upper < 0 || upper == 0 && range.endsWith("]"));
    }

    /** A prerelease sorts below its numeric release. Build metadata does not affect precedence. */
    private static int compare(String version, String numericBound)
    {
        String release = version.split("\\+", 2)[0];
        String[] parts = release.split("-", 2);
        String[] left = parts[0].split("\\.");
        String[] right = numericBound.split("\\.");

        for (int i = 0; i < Math.max(left.length, right.length); i++)
        {
            BigInteger a = i < left.length ? new BigInteger(left[i]) : BigInteger.ZERO;
            BigInteger b = i < right.length ? new BigInteger(right[i]) : BigInteger.ZERO;
            int result = a.compareTo(b);

            if (result != 0)
            {
                return result;
            }
        }

        return parts.length == 2 ? -1 : 0;
    }
}
