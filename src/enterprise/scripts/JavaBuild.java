import javax.tools.*;
import java.io.File;
import java.nio.file.*;
import java.util.*;

// javac through the in-process compiler: java Build.java <outDir> <srcDir>...
public class Build {
    public static void main(String[] a) throws Exception {
        var out = Path.of(a[0]);
        Files.createDirectories(out);
        var files = new ArrayList<File>();
        for (int i = 1; i < a.length; i++)
            try (var s = Files.walk(Path.of(a[i]))) { s.filter(p -> p.toString().endsWith(".java")).forEach(p -> files.add(p.toFile())); }
        var c = ToolProvider.getSystemJavaCompiler();
        var fm = c.getStandardFileManager(null, null, null);
        var ok = c.getTask(null, fm, null, List.of("-d", out.toString(), "-Xlint:all"), null, fm.getJavaFileObjectsFromFiles(files)).call();
        System.exit(ok ? 0 : 1);
    }
}
