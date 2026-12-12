import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Build check: ApiKindCheck &lt;plugin jar&gt; &lt;server libraries directory&gt; [guarded class ...]
 *
 * <p>Some Bukkit types changed between class and interface after 1.20.6 (InventoryView, Art, Biome, Sound, Attribute ...).
 * A direct call compiled against the newer API fails on 1.20.6 with IncompatibleClassChangeError, although it compiles
 * against both and the method exists in both. This check compares every method call in the jar with the old API.
 * Classes that are loaded on newer servers only are named as guarded.
 */
public class ApiKindCheck {
    public static void main(String[] args) throws IOException {
        Set<String> guarded = Set.copyOf(List.of(args).subList(2, args.length));
        Map<String, Boolean> isInterface = new HashMap<>();
        for (Path library : libraries(Path.of(args[1])))
            for (ClassModel type : classes(library))
                isInterface.put(type.thisClass().asInternalName(), (type.flags().flagsMask() & ClassFile.ACC_INTERFACE) != 0);
        if (!isInterface.containsKey("org/bukkit/inventory/InventoryView")) {
            System.err.println("No Bukkit API found in " + args[1]);
            System.exit(2);
        }
        Set<String> wrong = new TreeSet<>();
        for (ClassModel type : classes(Path.of(args[0]))) {
            String name = type.thisClass().asInternalName();
            if (guarded.contains(name)) continue;
            for (PoolEntry entry : type.constantPool()) {
                if (!(entry instanceof MemberRefEntry call) || entry instanceof FieldRefEntry) continue;
                Boolean old = isInterface.get(call.owner().asInternalName());
                if (old != null && old != (entry instanceof InterfaceMethodRefEntry))
                    wrong.add(name + " calls " + call.owner().asInternalName() + "." + call.name() + " as "
                            + (old ? "a class, it is an interface there" : "an interface, it is a class there"));
            }
        }
        if (wrong.isEmpty()) return;
        System.err.println("These calls fail on the old server API (IncompatibleClassChangeError). Use Core's compat access:");
        wrong.forEach(line -> System.err.println("  " + line));
        System.exit(1);
    }

    private static List<Path> libraries(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        for (String part : List.of("io/papermc/paper/paper-api", "net/kyori")) {
            if (!Files.isDirectory(root.resolve(part))) continue;
            try (var files = Files.walk(root.resolve(part))) { files.filter(f -> f.toString().endsWith(".jar")).forEach(out::add); }
        }
        return out;
    }

    private static List<ClassModel> classes(Path jar) throws IOException {
        List<ClassModel> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries()))
                if (entry.getName().endsWith(".class") && !entry.getName().startsWith("META-INF/") && !entry.getName().equals("module-info.class"))
                    out.add(ClassFile.of().parse(zip.getInputStream(entry).readAllBytes()));
        }
        return out;
    }
}
