package br.com.nuvemcustomfields.testsupport;

import br.com.nuvemcustomfields.entity.FeatureFlag;
import br.com.nuvemcustomfields.repository.FeatureFlagRepository;
import br.com.nuvemcustomfields.service.GlobalReleaseFlags;
import br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag;
import java.util.LinkedHashMap;
import java.util.Optional;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ReleaseFlagFixture {
    private final LinkedHashMap<String, FeatureFlag> rows = new LinkedHashMap<>();
    private final FeatureFlagRepository repository = mock(FeatureFlagRepository.class);
    private final GlobalReleaseFlags flags = new GlobalReleaseFlags(repository);

    public ReleaseFlagFixture(Flag... initial) {
        when(repository.findById(any())).thenAnswer(call -> Optional.ofNullable(rows.get(call.getArgument(0))));
        when(repository.findAllById(any())).thenAnswer(call -> {
            Iterable<String> keys = call.getArgument(0);
            var result = new java.util.ArrayList<FeatureFlag>();
            for (String key : keys) {
                if (rows.containsKey(key)) result.add(rows.get(key));
            }
            return result;
        });
        for (Flag flag : initial) set(flag, true);
    }

    public void set(Flag flag, boolean enabled) {
        var row = new FeatureFlag();
        row.setKey(flag.key());
        row.setEnabled(enabled);
        rows.put(flag.key(), row);
    }

    public GlobalReleaseFlags flags() { return flags; }

    public <T> T inject(T target) {
        ReflectionTestUtils.setField(target, "releaseFlags", flags);
        return target;
    }
}
