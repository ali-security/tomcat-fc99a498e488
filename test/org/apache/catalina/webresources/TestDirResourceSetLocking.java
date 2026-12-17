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
package org.apache.catalina.webresources;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.WebResource;
import org.apache.catalina.WebResourceLockSet;
import org.apache.catalina.startup.ExpandWar;

/**
 * Tests for the locking that prevents concurrent reads and writes (e.g. HTTP
 * GET and PUT / DELETE) of the same resource in a {@link DirResourceSet} from
 * observing a resource that is only partially written or that is deleted part
 * way through being processed (CVE-2024-50379).
 * <p>
 * The locks are keyed on the normalized, lower case path so that, on a case
 * insensitive file system, a write to one case variant of a path blocks
 * concurrent access to every other case variant of that path.
 */
public class TestDirResourceSetLocking {

    private static final String CONTENT_START = "<% out.println(\"first part\"); %>";
    private static final String CONTENT_END = "<% out.println(\"second part\"); %>";
    private static final String CONTENT = CONTENT_START + CONTENT_END;

    // How long to wait for an operation that should be blocked
    private static final long BLOCKED_WAIT_MILLIS = 1000;
    // How long to wait for an operation that should complete
    private static final long COMPLETION_WAIT_MILLIS = 10000;

    private File baseDir;
    private DirResourceSet dirResourceSet;


    @Before
    public void setUp() throws IOException {
        baseDir = Files.createTempDirectory("TestDirResourceSetLocking").toFile();
        TesterWebResourceRoot root = new TesterWebResourceRoot();
        dirResourceSet = new DirResourceSet(root, "/", baseDir.getAbsolutePath(), "/");
        dirResourceSet.setReadOnly(false);
        root.setMainResources(dirResourceSet);
    }


    @After
    public void tearDown() {
        ExpandWar.delete(baseDir);
    }


    /*
     * A resource must not be read while it is being written. Without the lock
     * the read sees a file that exists but only contains part of the content
     * that is being written.
     */
    @Test(timeout = 60000)
    public void testReadDuringWriteBlockedUntilWriteCompletes() throws Exception {
        BlockingWrite write = new BlockingWrite("/upload.jsp", false);
        ResourceRead read = new ResourceRead("/upload.jsp");
        boolean readCompletedDuringWrite;
        try {
            write.start();
            write.awaitPartiallyWritten();

            read.start();
            readCompletedDuringWrite = read.awaitCompletion(BLOCKED_WAIT_MILLIS);
        } finally {
            write.release();
        }
        write.assertCompleted();
        read.assertCompleted();

        Assert.assertFalse("Resource read while it was being written (exists [" + read.exists +
                "], content length [" + read.contentLength + "])", readCompletedDuringWrite);
        Assert.assertTrue(write.result);
        Assert.assertTrue(read.exists);
        Assert.assertEquals(CONTENT.length(), read.contentLength);
        Assert.assertEquals(CONTENT, read.content);

        // All the locks must have been released
        Assert.assertTrue(dirResourceSet.write("/upload.jsp",
                new ByteArrayInputStream(CONTENT.getBytes(StandardCharsets.ISO_8859_1)), true));
    }


    /*
     * CVE-2024-50379. On a case insensitive file system all of the case
     * variants of a path refer to the same file. A write to one case variant
     * must therefore block a concurrent read of any other case variant, else
     * the read can observe the file part way through the write and bypass the
     * case sensitivity checks (e.g. a JSP uploaded as "upload.JSP" via PUT
     * being served as "upload.jsp").
     */
    @Test(timeout = 60000)
    public void testReadOfCaseVariantDuringWriteBlockedUntilWriteCompletes() throws Exception {
        BlockingWrite write = new BlockingWrite("/upload.JSP", false);
        ResourceRead read = new ResourceRead("/upload.jsp");
        boolean readCompletedDuringWrite;
        try {
            write.start();
            write.awaitPartiallyWritten();

            read.start();
            readCompletedDuringWrite = read.awaitCompletion(BLOCKED_WAIT_MILLIS);
        } finally {
            write.release();
        }
        write.assertCompleted();
        read.assertCompleted();

        Assert.assertFalse("Case variant of the resource read while it was being written",
                readCompletedDuringWrite);
        Assert.assertTrue(write.result);
        // Whether the case variant exists depends on the case sensitivity of
        // the file system but, if it does, it must be the complete resource
        if (read.exists) {
            Assert.assertEquals(CONTENT.length(), read.contentLength);
        }
    }


    /*
     * A resource must not be deleted while it is being written.
     */
    @Test(timeout = 60000)
    public void testDeleteDuringWriteBlockedUntilWriteCompletes() throws Exception {
        File file = new File(baseDir, "delete.jsp");
        Files.write(file.toPath(), "original".getBytes(StandardCharsets.ISO_8859_1));
        WebResource resource = dirResourceSet.getResource("/delete.jsp");
        Assert.assertTrue(resource.exists());

        BlockingWrite write = new BlockingWrite("/delete.jsp", true);
        ResourceDelete delete = new ResourceDelete(resource);
        boolean deleteCompletedDuringWrite;
        try {
            write.start();
            write.awaitPartiallyWritten();

            delete.start();
            deleteCompletedDuringWrite = delete.awaitCompletion(BLOCKED_WAIT_MILLIS);
        } finally {
            write.release();
        }
        write.assertCompleted();
        delete.assertCompleted();

        Assert.assertFalse("Resource deleted while it was being written", deleteCompletedDuringWrite);
        Assert.assertTrue(write.result);
        Assert.assertTrue(delete.result);
        Assert.assertFalse(file.exists());
    }


    /*
     * The locking is per path. A write must not block access to a different
     * resource.
     */
    @Test(timeout = 60000)
    public void testReadOfDifferentPathDuringWriteNotBlocked() throws Exception {
        File other = new File(baseDir, "other.jsp");
        Files.write(other.toPath(), CONTENT.getBytes(StandardCharsets.ISO_8859_1));

        BlockingWrite write = new BlockingWrite("/upload.jsp", false);
        ResourceRead read = new ResourceRead("/other.jsp");
        boolean readCompletedDuringWrite;
        try {
            write.start();
            write.awaitPartiallyWritten();

            read.start();
            readCompletedDuringWrite = read.awaitCompletion(COMPLETION_WAIT_MILLIS);
        } finally {
            write.release();
        }
        write.assertCompleted();
        read.assertCompleted();

        Assert.assertTrue("Read of a different resource blocked by a write", readCompletedDuringWrite);
        Assert.assertTrue(write.result);
        Assert.assertTrue(read.exists);
        Assert.assertEquals(CONTENT, read.content);
    }


    /*
     * A directory may be named with or without a trailing '/' and getResource()
     * locks the path as requested before it adds the '/' for a directory. Both
     * spellings must share one lock, else a read of one and a write of the
     * other would not contend.
     */
    @Test(timeout = 60000)
    public void testLockKeyIgnoresTrailingSlash() throws Exception {
        WebResourceLockSet.ResourceLock lock1 = dirResourceSet.lockForRead("/dir");
        WebResourceLockSet.ResourceLock lock2 = dirResourceSet.lockForRead("/dir/");
        try {
            Assert.assertEquals("/dir", lock1.key);
            Assert.assertSame("A path with and without a trailing '/' must share a ResourceLock", lock1, lock2);
        } finally {
            dirResourceSet.unlockForRead(lock2);
            dirResourceSet.unlockForRead(lock1);
        }

        WebResourceLockSet.ResourceLock held = dirResourceSet.lockForRead("/dir");
        final CountDownLatch acquired = new CountDownLatch(1);
        Thread t = new Thread() {
            @Override
            public void run() {
                WebResourceLockSet.ResourceLock lock = dirResourceSet.lockForWrite("/dir/");
                acquired.countDown();
                dirResourceSet.unlockForWrite(lock);
            }
        };
        t.start();
        try {
            Assert.assertFalse("A write of /dir/ must not proceed while /dir is being read",
                    acquired.await(BLOCKED_WAIT_MILLIS, TimeUnit.MILLISECONDS));
        } finally {
            dirResourceSet.unlockForRead(held);
        }
        Assert.assertTrue(acquired.await(COMPLETION_WAIT_MILLIS, TimeUnit.MILLISECONDS));
        t.join(COMPLETION_WAIT_MILLIS);
    }


    private abstract static class Operation extends Thread {

        private final CountDownLatch done = new CountDownLatch(1);
        private volatile Throwable failure;

        Operation() {
            setDaemon(true);
        }

        @Override
        public final void run() {
            try {
                doOperation();
            } catch (Throwable t) {
                failure = t;
            } finally {
                done.countDown();
            }
        }

        protected abstract void doOperation() throws Exception;

        boolean awaitCompletion(long millis) throws InterruptedException {
            return done.await(millis, TimeUnit.MILLISECONDS);
        }

        void assertCompleted() throws InterruptedException {
            Assert.assertTrue(getClass().getSimpleName() + " did not complete",
                    awaitCompletion(COMPLETION_WAIT_MILLIS));
            if (failure != null) {
                throw new AssertionError(getClass().getSimpleName() + " failed", failure);
            }
        }
    }


    /*
     * Writes the resource, pausing part way through the write until released.
     */
    private class BlockingWrite extends Operation {

        private final String path;
        private final boolean overwrite;
        private final BlockingInputStream is = new BlockingInputStream();
        private volatile boolean result;

        BlockingWrite(String path, boolean overwrite) {
            this.path = path;
            this.overwrite = overwrite;
        }

        @Override
        protected void doOperation() {
            result = dirResourceSet.write(path, is, overwrite);
        }

        void awaitPartiallyWritten() throws InterruptedException {
            Assert.assertTrue("Write did not start",
                    is.partiallyRead.await(COMPLETION_WAIT_MILLIS, TimeUnit.MILLISECONDS));
        }

        void release() {
            is.release.countDown();
        }
    }


    private class ResourceRead extends Operation {

        private final String path;
        private volatile boolean exists;
        private volatile long contentLength = -1;
        private volatile String content;

        ResourceRead(String path) {
            this.path = path;
        }

        @Override
        protected void doOperation() {
            WebResource resource = dirResourceSet.getResource(path);
            exists = resource.exists();
            if (exists) {
                contentLength = resource.getContentLength();
                content = new String(resource.getContent(), StandardCharsets.ISO_8859_1);
            }
        }
    }


    private static class ResourceDelete extends Operation {

        private final WebResource resource;
        private volatile boolean result;

        ResourceDelete(WebResource resource) {
            this.resource = resource;
        }

        @Override
        protected void doOperation() {
            result = resource.delete();
        }
    }


    /*
     * Provides the first part of the content and then blocks until released
     * before providing the remainder of the content. By the time the second
     * read is made, the first part of the content has been written to the
     * file.
     */
    private static class BlockingInputStream extends InputStream {

        private final byte[] bytes = CONTENT.getBytes(StandardCharsets.ISO_8859_1);
        private final int split = CONTENT_START.length();
        private final CountDownLatch partiallyRead = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private int pos = 0;

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int len = read(b, 0, 1);
            if (len == -1) {
                return -1;
            }
            return b[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (pos == split) {
                partiallyRead.countDown();
                try {
                    if (!release.await(COMPLETION_WAIT_MILLIS * 3, TimeUnit.MILLISECONDS)) {
                        throw new IOException("Write was not released");
                    }
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
            if (pos >= bytes.length) {
                return -1;
            }
            int limit = pos < split ? split : bytes.length;
            int count = Math.min(len, limit - pos);
            System.arraycopy(bytes, pos, b, off, count);
            pos += count;
            return count;
        }
    }
}
