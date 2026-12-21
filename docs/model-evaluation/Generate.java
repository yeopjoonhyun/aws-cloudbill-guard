import com.cloudbillguard.fakedata.FakeDataGenerator;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.Map;

public class Generate {
    public static void main(String[] args) throws Exception {
        int first = args.length > 1 ? Integer.parseInt(args[1]) : 101;
        for (int seed = first; seed < first + 50; seed++) {
            FakeDataGenerator.generate(seed, 5, YearMonth.of(2026, 9), 3,
                    Map.of("SPIKE", 3), Path.of(args[0]));
        }
    }
}
