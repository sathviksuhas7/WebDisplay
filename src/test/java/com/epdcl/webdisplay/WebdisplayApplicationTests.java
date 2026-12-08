package com.epdcl.webdisplay;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// The full app starts here: keep it away from real documents, keys and backups.
@SpringBootTest(properties = {
		"app.document.upload-dir=${java.io.tmpdir}/webdisplay-test/id-documents",
		"app.document.quarantine.dir=${java.io.tmpdir}/webdisplay-test/quarantine",
		"app.document.encryption.key-file=${java.io.tmpdir}/webdisplay-test/keys/document.key",
		"app.backup.monitor=false",
		"app.alerts.enabled=false"
})
class WebdisplayApplicationTests {

	@Test
	void contextLoads() {
	}

}
