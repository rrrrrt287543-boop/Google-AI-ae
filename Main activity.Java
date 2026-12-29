package com.example.minimalai;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public class MainActivity extends AppCompatActivity {

    private static final String BASE_AI_URL = "https://www.google.com/search?udm=50";
    private static final String ACCOUNT_SIGNIN_URL =
            "https://accounts.google.com/ServiceLogin?continue=" +
                    Uri.encode(BASE_AI_URL);

    private WebView webView;
    private ProgressBar progressBar;
    private LinearLayout inputDock;
    private EditText etQuery;
    private Button btnCornerTrigger;
    private Button btnLang;

    private String speechLocale = "en-IN";
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingWebPermissionRequest;

    // Speech-to-text launcher
    private final ActivityResultLauncher<Intent> speechLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    ArrayList<String> matches = result.getData()
                            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                    if (matches != null && !matches.isEmpty()) {
                        String existing = etQuery.getText().toString().trim();
                        String spoken = matches.get(0);
                        String combined = existing.isEmpty() ? spoken : existing + " " + spoken;
                        etQuery.setText(combined);
                        etQuery.setSelection(combined.length());
                    }
                }
            });

    // File chooser launcher for WebView <input type="file">
    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] results = WebChromeClient.FileChooserParams.parseResult(
                        result.getResultCode(), result.getData());
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    // Runtime audio permission launcher (used by WebView mic requests)
    private final ActivityResultLauncher<String> audioPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (pendingWebPermissionRequest != null) {
                    if (granted) {
                        pendingWebPermissionRequest.grant(pendingWebPermissionRequest.getResources());
                    } else {
                        pendingWebPermissionRequest.deny();
                    }
                    pendingWebPermissionRequest = null;
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webView);
        progressBar = findViewById(R.id.progressBar);
        inputDock = findViewById(R.id.inputDock);
        etQuery = findViewById(R.id.etQuery);
        btnCornerTrigger = findViewById(R.id.btnCornerTrigger);
        btnLang = findViewById(R.id.btnLang);

        setupTopBar();
        setupInputDock();
        setupWebView();
        setupBackNavigation();

        // Open directly into guest-mode AI workspace
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl(BASE_AI_URL);
        }
    }

    private void setupTopBar() {
        findViewById(R.id.btnBack).setOnClickListener(v -> {
            if (webView.canGoBack()) {
                webView.goBack();
            }
        });

        findViewById(R.id.btnReload).setOnClickListener(v -> webView.reload());

        findViewById(R.id.btnHome).setOnClickListener(v -> webView.loadUrl(BASE_AI_URL));

        findViewById(R.id.btnAccount).setOnClickListener(v -> {
            setDockVisible(false);
            webView.loadUrl(ACCOUNT_SIGNIN_URL);
        });
    }

    private void setupInputDock() {
        btnCornerTrigger.setOnClickListener(v -> {
            boolean willOpen = inputDock.getVisibility() != View.VISIBLE;
            setDockVisible(willOpen);
        });

        // Toggle between en-IN and bn-BD for speech recognition
        btnLang.setOnClickListener(v -> {
            if ("en-IN".equals(speechLocale)) {
                speechLocale = "bn-BD";
                btnLang.setText("BN");
            } else {
                speechLocale = "en-IN";
                btnLang.setText("EN");
            }
        });

        findViewById(R.id.btnMic).setOnClickListener(v -> startSpeechRecognition());

        findViewById(R.id.btnSend).setOnClickListener(v -> submitQuery());

        etQuery.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitQuery();
                return true;
            }
            return false;
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        // Persistent cookies for login sessions & chat history
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);

        // Remove "; wv" token so accounts.google.com sign-in flows work reliably
        String defaultUa = settings.getUserAgentString();
        if (defaultUa != null) {
            settings.setUserAgentString(defaultUa.replace("; wv", ""));
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;

                String scheme = uri.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                    openExternally(uri);
                    return true;
                }

                if (isAllowedInAppHost(uri.getHost())) {
                    return false; // Load inside WebView
                }

                openExternally(uri);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress < 100) {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                } else {
                    progressBar.setVisibility(View.GONE);
                }
            }

            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams fileChooserParams
            ) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                try {
                    fileChooserLauncher.launch(fileChooserParams.createIntent());
                    return true;
                } catch (ActivityNotFoundException e) {
                    MainActivity.this.filePathCallback = null;
                    Toast.makeText(MainActivity.this, "No file picker available", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                for (String resource : request.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO)
                                == PackageManager.PERMISSION_GRANTED) {
                            request.grant(request.getResources());
                        } else {
                            pendingWebPermissionRequest = request;
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
                        }
                        return;
                    }
                }
                request.deny();
            }
        });
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                // 1. Close input dock first
                if (inputDock.getVisibility() == View.VISIBLE) {
                    setDockVisible(false);
                    return;
                }
                // 2. Navigate back inside WebView
                if (webView.canGoBack()) {
                    webView.goBack();
                    return;
                }
                // 3. Exit activity
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });
    }

    private void setDockVisible(boolean visible) {
        if (visible) {
            inputDock.setVisibility(View.VISIBLE);
            btnCornerTrigger.setVisibility(View.GONE);
            etQuery.requestFocus();
            showKeyboard(etQuery);
        } else {
            hideKeyboard(etQuery);
            inputDock.setVisibility(View.GONE);
            btnCornerTrigger.setVisibility(View.VISIBLE);
        }
    }

    private void startSpeechRecognition() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLocale);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your query (" + speechLocale + ")");

        try {
            speechLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Speech recognition not available on this device", Toast.LENGTH_SHORT).show();
        }
    }

    private void submitQuery() {
        String query = etQuery.getText().toString().trim();
        if (TextUtils.isEmpty(query)) return;

        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String url = BASE_AI_URL + "&q=" + encoded;

        etQuery.setText("");
        setDockVisible(false);
        webView.loadUrl(url);
        webView.requestFocus();
    }

    private boolean isAllowedInAppHost(String host) {
        if (host == null) return false;
        String lower = host.toLowerCase();
        return lower.equals("google.com")
                || lower.endsWith(".google.com")
                || lower.endsWith(".gstatic.com")
                || lower.endsWith(".googleapis.com")
                || lower.endsWith(".googleusercontent.com");
    }

    private void openExternally(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Cannot open link", Toast.LENGTH_SHORT).show();
        }
    }

    private void showKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) {
            webView.saveState(outState);
        }
    }

    @Override
    protected void onDestroy() {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (pendingWebPermissionRequest != null) {
            pendingWebPermissionRequest.deny();
            pendingWebPermissionRequest = null;
        }
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
