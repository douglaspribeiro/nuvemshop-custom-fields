package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.StoreSalesSync;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BuyerStorageUsageService {
    private final JdbcTemplate jdbc;
    private final BuyerUploadLedger ledger;
    public BuyerStorageUsageService(JdbcTemplate jdbc,BuyerUploadLedger ledger){this.jdbc=jdbc;this.ledger=ledger;}
    public record StateUsage(String state,long files,long bytes) {
        public String label(){return switch(state){
            case "RESERVED" -> "Uploads em andamento (reservado)";
            case "TEMPORARY" -> "Temporários";
            case "CART" -> "No carrinho";
            case "ORDERED" -> "Vinculados a pedidos";
            case "DELETING" -> "Aguardando exclusão";
            default -> state;
        };}
        public String formattedBytes(){return format(bytes);}
    }
    public record Summary(long occupiedBytes,long quotaBytes,long availableBytes,long files,long pendingBytes,List<StateUsage> states) {
        public boolean hasQuota(){return quotaBytes>0;}
        public double percent(){return hasQuota()?occupiedBytes*100.0/quotaBytes:0;}
        public double progressPercent(){return Math.min(100,percent());}
        public String formattedPercent(){return String.format(Locale.forLanguageTag("pt-BR"),"%.1f%%",percent());}
        public String occupied(){return format(occupiedBytes);}
        public String quota(){return format(quotaBytes);}
        public String available(){return format(availableBytes);}
        public String pending(){return format(pendingBytes);}
    }

    public record StoreUsage(long storeId, boolean storeExists, String name, String syncIssue, List<StateUsage> states) {
        public long files() { return states.stream().mapToLong(StateUsage::files).sum(); }
        public long cartFiles() { return countFiles(states, "CART"); }
        public long orderedFiles() { return countFiles(states, "ORDERED"); }
        public long bytes() { return states.stream().mapToLong(StateUsage::bytes).sum(); }
        public String formattedBytes() { return format(bytes()); }
    }

    public record Report(List<StoreUsage> stores, List<StateUsage> states) {
        public long files() { return states.stream().mapToLong(StateUsage::files).sum(); }
        public long cartFiles() { return countFiles(states, "CART"); }
        public long orderedFiles() { return countFiles(states, "ORDERED"); }
        public String formattedBytes() { return format(states.stream().mapToLong(StateUsage::bytes).sum()); }
    }

    private record StoreInfo(long id, boolean exists, String name, String syncIssue) {}
    private record StoreStateUsage(StoreInfo store, StateUsage usage) {}

    @Transactional(readOnly = true)
    public Report report() {
        var rows = jdbc.query("""
                select u.store_id, s.store_id as registered_id, s.store_name, sales_sync.last_error, u.state,
                       count(*) as files, coalesce(sum(u.size_bytes), 0) as bytes
                from buyer_uploads u
                left join stores s on s.store_id = u.store_id
                left join store_sales_sync sales_sync on sales_sync.store_id = u.store_id
                where u.state not in ('DELETED', 'EXPIRED')
                group by u.store_id, s.store_id, s.store_name, sales_sync.last_error, u.state
                """, (row, index) -> new StoreStateUsage(
                new StoreInfo(row.getLong("store_id"), row.getObject("registered_id") != null,
                        row.getString("store_name"), StoreSalesSync.issueLabel(row.getString("last_error"))),
                new StateUsage(row.getString("state"), row.getLong("files"), row.getLong("bytes"))));
        var stores = rows.stream()
                .collect(Collectors.groupingBy(StoreStateUsage::store, Collectors.mapping(StoreStateUsage::usage, Collectors.toList())))
                .entrySet().stream()
                .map(entry -> {
                    StoreInfo store = entry.getKey();
                    return new StoreUsage(store.id(), store.exists(), store.name(), store.syncIssue(), entry.getValue());
                })
                .sorted(Comparator.comparingLong(StoreUsage::cartFiles).reversed()
                        .thenComparing(Comparator.comparingLong(StoreUsage::bytes).reversed())
                        .thenComparingLong(StoreUsage::storeId))
                .toList();
        var states = rows.stream().map(StoreStateUsage::usage)
                .collect(Collectors.toMap(StateUsage::state, state -> state,
                        (left, right) -> new StateUsage(left.state(), left.files() + right.files(), left.bytes() + right.bytes())))
                .values().stream().sorted(Comparator.comparingLong(StateUsage::files).reversed().thenComparing(StateUsage::state))
                .toList();
        return new Report(stores, states);
    }

    private static long countFiles(List<StateUsage> states, String name) {
        return states.stream().filter(state -> name.equals(state.state())).mapToLong(StateUsage::files).sum();
    }

    @Transactional(readOnly=true)
    public Summary summary(long storeId){
        var usage=ledger.usage(storeId);
        var states=jdbc.query("select state,count(*) as files,coalesce(sum(size_bytes),0) as bytes from buyer_uploads "
                +"where store_id=? and state not in ('DELETED','EXPIRED') group by state order by state",
                (row,index)->new StateUsage(row.getString("state"),row.getLong("files"),row.getLong("bytes")),storeId);
        return new Summary(usage.occupiedBytes(),usage.quotaBytes(),Math.max(0,usage.quotaBytes()-usage.occupiedBytes()),
                states.stream().mapToLong(StateUsage::files).sum(),states.stream().filter(s->s.state().equals("DELETING")).mapToLong(StateUsage::bytes).sum(),states);
    }
    private static String format(long bytes){
        String[] units={"B","KB","MB","GB","TB"};double amount=bytes;int unit=0;
        while(amount>=1000 && unit<units.length-1){amount/=1000;unit++;}
        return String.format(Locale.forLanguageTag("pt-BR"),unit==0?"%.0f %s":"%.2f %s",amount,units[unit]);
    }
}
