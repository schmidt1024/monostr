package com.monostr.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import java.util.ArrayList;

/**
 * Plays the sharing app for ShareTargetTest: started with the names to share, it starts Monostr's share target with a read
 * grant for them, as a gallery's share sheet does, and finishes. It runs in the test APK's uid, which may grant its provider's
 * files. Java: the test APK's own process has no Kotlin standard library.
 */
public class ShareTestSender extends Activity {
    public static final String EXTRA_NAMES = "names";
    public static final String EXTRA_TYPE = "type";
    public static final String EXTRA_TARGET = "target";

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ArrayList<String> names = getIntent().getStringArrayListExtra(EXTRA_NAMES);
        ArrayList<Uri> uris = new ArrayList<>();
        if (names != null) for (String name : names) uris.add(ShareTestProvider.uri(name));
        Intent share = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE)
            .setClassName(getIntent().getStringExtra(EXTRA_TARGET), "com.monostr.app.share.ShareActivity")
            .setType(getIntent().getStringExtra(EXTRA_TYPE))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (uris.size() == 1) share.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else share.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        startActivity(share);
        finish();
    }
}
