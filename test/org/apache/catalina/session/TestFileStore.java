/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.session;

import java.io.File;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.startup.LoggingBaseTest;
import org.apache.tomcat.unittest.TesterContext;

public class TestFileStore extends LoggingBaseTest {

    private StandardManager manager;
    private File storeDir;
    private FileStore fileStore;


    @Override
    @Before
    public void setUp() throws Exception {
        super.setUp();

        manager = new StandardManager();
        manager.setContext(new TesterContext());

        storeDir = new File(getTemporaryDirectory(), "sessions");
        fileStore = createStore(storeDir);
    }


    @Test
    public void testSaveLoadRemove() throws Exception {
        fileStore.save(createSession("valid"));

        Assert.assertTrue(new File(storeDir, "valid.session").isFile());
        Assert.assertEquals(1, fileStore.getSize());
        Assert.assertTrue(Arrays.asList(fileStore.keys()).contains("valid"));

        StandardSession loaded = (StandardSession) fileStore.load("valid");
        Assert.assertNotNull(loaded);
        Assert.assertEquals("valid", loaded.getIdInternal());

        fileStore.remove("valid");
        Assert.assertFalse(new File(storeDir, "valid.session").exists());
        Assert.assertNull(fileStore.load("valid"));
    }


    /*
     * A session ID that uses path traversal must not cause a file outside of
     * the storage directory to be deserialized.
     */
    @Test
    public void testLoadPathTraversal() throws Exception {
        File outsideFile = createSessionFile(getTemporaryDirectory(), "evil");

        Assert.assertNull(fileStore.load("../evil"));
        Assert.assertTrue(outsideFile.isFile());
    }


    /*
     * The storage directory must be compared as a directory, not as a String
     * prefix. A directory whose name starts with the name of the storage
     * directory is still outside of the storage directory.
     */
    @Test
    public void testLoadSiblingDirectoryWithSamePrefix() throws Exception {
        File siblingDir = new File(getTemporaryDirectory(), "sessions-other");
        createSessionFile(siblingDir, "evil");

        Assert.assertNull(fileStore.load("../sessions-other/evil"));
    }


    @Test
    public void testRemovePathTraversal() throws Exception {
        File outsideFile = createSessionFile(getTemporaryDirectory(), "victim");
        File siblingFile = createSessionFile(
                new File(getTemporaryDirectory(), "sessions-other"), "victim");

        fileStore.remove("../victim");
        fileStore.remove("../sessions-other/victim");

        Assert.assertTrue(outsideFile.isFile());
        Assert.assertTrue(siblingFile.isFile());
    }


    @Test
    public void testSavePathTraversal() throws Exception {
        fileStore.save(createSession("../written"));
        fileStore.save(createSession("../sessions-other/written"));

        Assert.assertFalse(new File(getTemporaryDirectory(), "written.session").exists());
        Assert.assertFalse(new File(getTemporaryDirectory(),
                "sessions-other/written.session").exists());
    }


    private FileStore createStore(File dir) {
        FileStore store = new FileStore();
        store.setManager(manager);
        store.setDirectory(dir.getAbsolutePath());
        return store;
    }


    private StandardSession createSession(String id) {
        StandardSession session = new StandardSession(manager);
        session.setValid(true);
        session.setCreationTime(System.currentTimeMillis());
        session.setMaxInactiveInterval(-1);
        session.setId(id, false);
        return session;
    }


    private File createSessionFile(File dir, String id) throws Exception {
        createStore(dir).save(createSession(id));
        File file = new File(dir, id + ".session");
        Assert.assertTrue(file.isFile());
        return file;
    }
}
