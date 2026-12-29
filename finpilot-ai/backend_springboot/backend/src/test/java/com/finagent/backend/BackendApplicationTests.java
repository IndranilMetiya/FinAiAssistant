package com.finagent.backend;

import org.junit.jupiter.api.Test;

// Starting the context also applies every migration to an empty database
// and checks the result against the entities.
class BackendApplicationTests extends DatabaseTest {

	@Test
	void contextLoads() {
	}

}
