package vn.hust.ir.description;

import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.sql.SQLException;
import java.util.List;

public class IntroductionRunner {
    public IntroductionBuilder.Result run(Db db, Object os, Object analyzer,
                                          List<String> indices, int batchSize) throws SQLException {
        IntroductionBuilder.Result result =
                new IntroductionBuilder().build(db.allDocuments(), db.allLinksWithOrder());
        db.beginBatch();
        try {
            for (Document d : result.discoveredDocs()) db.insertDiscoveredIfMissing(d);
            for (Document d : result.documents().values()) {
                db.updateIntroduction(d.url, d.introduction == null ? "" : d.introduction);
            }
            db.commitBatch();
        } catch (SQLException e) {
            db.rollbackBatch();
            throw e;
        }
        return result;
    }
}
