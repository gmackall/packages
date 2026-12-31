// Copyright 2013 The Flutter Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

/*
 * Copyright (C) 2007-2008 OpenIntents.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * This file was modified by the Flutter authors from the following original file:
 * https://raw.githubusercontent.com/iPaulPro/aFileChooser/master/aFileChooser/src/com/ipaulpro/afilechooser/utils/FileUtils.java
 */

package io.flutter.plugins.imagepicker;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.SQLException;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.flutter.Log;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

class FileUtils {
  /**
   * Copies the file from the given content URI to a temporary directory, retaining the original
   * file name if possible.
   *
   * <p>If the filename contains path indirection or separators (.. or /), the end file name will be
   * the segment after the final separator, with indirection replaced by underscores. E.g.
   * "example/../..file.png" -> "_file.png". See: <a
   * href="https://developer.android.com/privacy-and-security/risks/untrustworthy-contentprovider-provided-filename">Improperly
   * trusting ContentProvider-provided filename</a>.
   *
   * <p>Each file is placed in its own directory to avoid conflicts according to the following
   * scheme: {cacheDir}/{randomUuid}/{fileName}
   *
   * <p>File extension is changed to match MIME type of the file, if known. Otherwise, the extension
   * is left unchanged.
   *
   * <p>If the original file name is unknown, a predefined "image_picker" filename is used and the
   * file extension is deduced from the mime type (with fallback to ".jpg" in case of failure).
   *
   * @return the path to the copy, or null if the copy failed or was shorter than the reported size.
   */
  @Nullable
  String getPathFromUri(final Context context, final Uri uri) {
    File targetDirectory = null;
    File outputFile = null;
    ContentResolver resolver = context.getContentResolver();
    try (InputStream inputStream = resolver.openInputStream(uri)) {
      if (inputStream == null) {
        // `ContentResolver#openInputStream()` returns null when the provider cannot serve the
        // item (for example after the provider crashed, or for a cloud-only photo it could not
        // fetch). Treat it like any other unreadable item so the caller reports an error.
        return null;
      }
      String fileName = null;
      long expectedSize = 0;
      try (Cursor cursor = queryFileMetadata(resolver, uri)) {
        if (cursor != null && cursor.moveToFirst()) {
          // A malformed value in one column should not prevent reading the other.
          fileName = getDisplayName(cursor);
          expectedSize = getExpectedSize(cursor);
        }
      } catch (RuntimeException e) {
        // Some providers allow reading the stream but not querying its metadata.
      }

      String extension = getImageExtension(context, uri);

      if (fileName == null) {
        Log.w("FileUtils", "Cannot get file name for " + uri);
        if (extension == null) extension = ".jpg";
        fileName = "image_picker" + extension;
      } else if (extension != null) {
        fileName = getBaseName(fileName) + extension;
      }
      File directory = new File(context.getCacheDir(), UUID.randomUUID().toString());
      if (!directory.mkdir()) {
        return null;
      }
      targetDirectory = directory;
      String filePath = new File(targetDirectory, fileName).getPath();
      outputFile = saferOpenFile(filePath, targetDirectory.getCanonicalPath());
      try (OutputStream outputStream = new FileOutputStream(outputFile)) {
        // A cloud provider can signal EOF instead of throwing when a download fails. Only reject
        // short reads: providers may omit the size, report zero, or send more bytes than expected.
        long bytesCopied = copy(inputStream, outputStream);
        if (bytesCopied < expectedSize) {
          Log.w(
              "FileUtils",
              "Incomplete copy: received " + bytesCopied + " of " + expectedSize + " bytes.");
          throw new EOFException();
        }
      }
    } catch (IOException | SecurityException | IllegalArgumentException e) {
      // openInputStream can throw SecurityException
      // (https://github.com/flutter/flutter/issues/100025),
      // and saferOpenFile can throw IllegalArgumentException. Even a failure when closing a stream
      // can leave an incomplete file in the cache.
      if (outputFile != null) {
        outputFile.delete();
      }
      if (targetDirectory != null) {
        targetDirectory.delete();
      }
      return null;
    }
    // TODO(SynSzakala) according to the docs, `deleteOnExit` does not work reliably on Android;
    // we should preferably just clear the picked files after the app startup.
    targetDirectory.deleteOnExit();
    return outputFile.getPath();
  }

  /**
   * @return extension of image with dot, or null if it's empty.
   */
  private static String getImageExtension(Context context, Uri uriImage) {
    String extension;

    try {
      if (uriImage.getScheme().equals(ContentResolver.SCHEME_CONTENT)) {
        final MimeTypeMap mime = MimeTypeMap.getSingleton();
        extension = mime.getExtensionFromMimeType(context.getContentResolver().getType(uriImage));
      } else {
        extension =
            MimeTypeMap.getFileExtensionFromUrl(
                Uri.fromFile(new File(uriImage.getPath())).toString());
      }
    } catch (Exception e) {
      return null;
    }

    if (extension == null || extension.isEmpty()) {
      return null;
    }

    return "." + sanitizeFilename(extension);
  }

  // From
  // https://developer.android.com/privacy-and-security/risks/untrustworthy-contentprovider-provided-filename#sanitize-provided-filenames.
  protected static @Nullable String sanitizeFilename(@Nullable String displayName) {
    if (displayName == null) {
      return null;
    }

    String[] badCharacters = new String[] {"..", "/"};
    String[] segments = displayName.split("/");
    String fileName = segments[segments.length - 1];
    for (String suspString : badCharacters) {
      fileName = fileName.replace(suspString, "_");
    }
    return fileName;
  }

  /**
   * Use with file name sanitization and an non-guessable directory. From <a
   * href="https://developer.android.com/privacy-and-security/risks/path-traversal#path-traversal-mitigations">...</a>.
   */
  protected static @NonNull File saferOpenFile(@NonNull String path, @NonNull String expectedDir)
      throws IllegalArgumentException, IOException {
    File f = new File(path);
    String canonicalPath = f.getCanonicalPath();
    if (!canonicalPath.startsWith(expectedDir)) {
      throw new IllegalArgumentException(
          "Trying to open path outside of the expected directory. File: "
              + f.getCanonicalPath()
              + " was expected to be within directory: "
              + expectedDir
              + ".");
    }
    return f;
  }

  private static @Nullable Cursor queryFileMetadata(ContentResolver resolver, Uri uri) {
    try {
      return resolver.query(
          uri, new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
    } catch (IllegalArgumentException | UnsupportedOperationException | SQLException e) {
      // Preserve the original name for providers that reject the size column.
      return resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null);
    }
  }

  private static @Nullable String getDisplayName(Cursor cursor) {
    try {
      int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
      return index >= 0 && !cursor.isNull(index) ? sanitizeFilename(cursor.getString(index)) : null;
    } catch (RuntimeException ignored) {
      return null;
    }
  }

  private static long getExpectedSize(Cursor cursor) {
    try {
      int index = cursor.getColumnIndex(OpenableColumns.SIZE);
      return index >= 0 && !cursor.isNull(index) ? cursor.getLong(index) : 0;
    } catch (RuntimeException ignored) {
      return 0;
    }
  }

  private static long copy(InputStream in, OutputStream out) throws IOException {
    final byte[] buffer = new byte[4 * 1024];
    long total = 0;
    int bytesRead;
    while ((bytesRead = in.read(buffer)) != -1) {
      out.write(buffer, 0, bytesRead);
      total += bytesRead;
    }
    out.flush();
    return total;
  }

  private static String getBaseName(String fileName) {
    int lastDotIndex = fileName.lastIndexOf('.');
    if (lastDotIndex < 0) {
      return fileName;
    }
    // Basename is everything before the last '.'.
    return fileName.substring(0, lastDotIndex);
  }
}
