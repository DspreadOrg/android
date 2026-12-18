package com.dspread.pos.ui.payment;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;

import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.databinding.DataBindingUtil;

import com.dspread.pos.dualScreen.manager.ViceScreenManager;
import com.dspread.pos.dualScreen.view.ProcessingDisplayView;
import com.dspread.pos.posAPI.ConnectionServiceCallback;
import com.dspread.pos.posAPI.POSManager;
import com.dspread.pos.posAPI.PaymentServiceCallback;
import com.dspread.pos.ui.payment.pinkeyboard.KeyboardUtil;
import com.dspread.pos.ui.payment.pinkeyboard.MyKeyboardView;
import com.dspread.pos.ui.payment.pinkeyboard.PinPadDialog;
import com.dspread.pos.ui.payment.pinkeyboard.PinPadView;
import com.dspread.pos.utils.AdvancedBinDetector;
import com.dspread.pos.utils.DeviceModelUtils;
import com.dspread.pos.utils.DeviceUtils;
import com.dspread.pos.utils.HandleTxnsResultUtils;
import com.dspread.pos.utils.LogFileConfig;
import com.dspread.pos.utils.PaymentFlowState;
import com.dspread.pos.utils.QPOSUtil;
import com.dspread.pos.utils.TLV;
import com.dspread.pos.utils.TLVParser;
import com.dspread.pos.utils.TRACE;
import com.dspread.pos_android_app.BR;
import com.dspread.pos_android_app.R;
import com.dspread.pos_android_app.databinding.ActivityPaymentDefaultBinding;
import com.dspread.pos_android_app.databinding.ActivityPaymentFrontNfcBinding;
import com.dspread.pos_android_app.databinding.ActivityPaymentSmallScreenBinding;
import com.dspread.xpos.QPOSService;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Hashtable;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import me.goldze.mvvmhabit.base.BaseActivity;
import me.goldze.mvvmhabit.utils.SPUtils;
import me.goldze.mvvmhabit.utils.ToastUtils;

public class PaymentActivity extends BaseActivity<ActivityPaymentDefaultBinding, PaymentViewModel> implements PaymentServiceCallback {

    private String amount;
    private String deviceAddress;
    private KeyboardUtil keyboardUtil;
    public PinPadDialog pinPadDialog;
    private boolean isPinBack = false;//
    private PaymentServiceCallback paymentServiceCallback;
    private String terminalTime;
    private String maskedPAN;
    private ConnectionServiceCallback connectionCallback;
    private Handler handler;
    private Runnable runnable;
    private int currentIndex = 0;
    private AtomicBoolean isStarting = new AtomicBoolean(false);
    private volatile boolean isImageSwitcherActive = false;
    private final int[] imageResources = {R.mipmap.ic_insert_new_d70, R.mipmap.ic_tap_new_d70, R.mipmap.ic_swipe_new_d70};
    private final String[] textResources = {"<span style='color:red'>Insert</span><span style='color:black'>, tap or swipe</span>", "<span style='color:black'>Insert, </span><span style='color:red'>tap</span> <span style='color:black'>or swipe</span>", "<span style='color:black'>Insert, tap or </span><span style='color:red'>swipe</span>"};
    private ActivityPaymentDefaultBinding defaultBinding;
    private ActivityPaymentSmallScreenBinding smallScreenBinding;
    private ActivityPaymentFrontNfcBinding frontNfcBinding;
    private ViceScreenManager vsManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // External USB amounts must not interrupt the in-progress payment flow.
        PaymentFlowState.onScreenStarted();
    }

    @Override
    public int initContentView(Bundle savedInstanceState) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (DeviceUtils.getScreenSize(this) <= 3.0) {
            return R.layout.activity_payment_small_screen;
        } else if (DeviceUtils.isFrontNFCDevices()) {//改成尺寸判断
            return R.layout.activity_payment_front_nfc;
        } else {
            return R.layout.activity_payment_default;
        }
    }

    @Override
    public int initVariableId() {
        return BR.viewModel;
    }

    /**
     * Initialize payment activity data
     * Sets up initial UI state and starts transaction
     */
    @Override
    public void initData() {
        TRACE.i("SN: " + SPUtils.getInstance().getString("posID") + " POSINFO: " + SPUtils.getInstance().getString("firmwareVersion"));
        updateDeviceInfoUI();
        if(DeviceModelUtils.isD80()){
            ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(this);
            if(viceScreenManager.getPowerOnStatus() == 1){
                // 创建副屏视图:加载 D80_checkCard.json 动画
                FrameLayout viceRoot = new FrameLayout(this);
                viceRoot.setBackgroundColor(Color.WHITE);
                viceRoot.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

                com.airbnb.lottie.LottieAnimationView animationView = new com.airbnb.lottie.LottieAnimationView(this);
                animationView.setAnimation("D80_checkCard.json");
                animationView.setImageAssetsFolder("D80_images/");
                animationView.loop(true);
                animationView.playAnimation();
                viceRoot.addView(animationView, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                viceScreenManager.show(viceRoot);
            }
        }
        viewModel.titleText.set("Paymenting");
        paymentServiceCallback = new PaymentCallback();
        amount = getIntent().getStringExtra("amount");
        deviceAddress = getIntent().getStringExtra("deviceAddress");
        viewModel.displayAmount(DeviceUtils.convertAmountToCents(amount));//ui

        initConnectionCallback();
        TRACE.i("start Transaction -===");
        startTransaction();


    }

    @Override
    public void initViewObservable() {
        super.initViewObservable();
        viewModel.isOnlineSuccess.observe(this, aBoolean -> {
            if (aBoolean) {
                viewModel.setTransactionSuccess();
                TRACE.d("initViewObservable maskedPAN:" + maskedPAN);
                paymentStatus(amount, maskedPAN, terminalTime, "");
            } else {
                viewModel.setTransactionFailed(getString(R.string.network_error_msg));
                paymentStatus("", "", "", getString(R.string.network_error_msg));
            }
        });
    }

    private void initCommonUI() {
        if (defaultBinding != null) {
            defaultBinding.pinpadEditText.setText("");
            setupCommonAnimation();
        }
    }

    private void initSmallScreenUI() {
        if (smallScreenBinding != null) {
            setupImageSwitcher();
        }
    }

    private void initFrontNFCUI() {
        if (frontNfcBinding != null) {
            setupFrontNFCAnimation();
        }
    }
    private void setupFrontNFCAnimation() {
        if (frontNfcBinding != null) {
            ConstraintLayout.LayoutParams params = (ConstraintLayout.LayoutParams) frontNfcBinding.animationView.getLayoutParams();
            if (DeviceModelUtils.isD35()){
                frontNfcBinding.ivCardGuide.setMinimumHeight(50);
                frontNfcBinding.txtWaitInsertTapCard.setTextSize(13);
                frontNfcBinding.txtDeviceInfo.setTextSize(12);
                params.topMargin = DeviceUtils.dpToPx(this, 25);//50.25mm
                if (frontNfcBinding.ivCardGuide != null) {
                    frontNfcBinding.ivCardGuide.setImageResource(R.drawable.ic_payguide_d35);
                }
            } else if ("D50".equals(DeviceUtils.getPhoneModel())) {
                if (DeviceUtils.isAppInstalled(getApplicationContext(), DeviceUtils.UART_AIDL_SERVICE_APP_PACKAGE_NAME)) {
                    frontNfcBinding.ivCardGuide.setMinimumHeight(80);
                    frontNfcBinding.txtWaitInsertTapCard.setTextSize(18);
                    frontNfcBinding.txtDeviceInfo.setTextSize(16);
                    params.topMargin = DeviceUtils.dpToPx(this, 125);//57.53mm
                    params.rightMargin = DeviceUtils.dpToPx(this, 10);//36.55mm
                } else {
                    params.topMargin = DeviceUtils.dpToPx(this, 0);//40.7mm
                }
                if (frontNfcBinding.ivCardGuide != null) {
                    frontNfcBinding.ivCardGuide.setImageResource(R.mipmap.ic_payguide_d50);
                }
            }
        }
    }

    private void setupImageSwitcher() {
        isImageSwitcherActive = true;
        handler = new Handler(Looper.getMainLooper());
        runnable = new Runnable() {
            @Override
            public void run() {
                if (!isImageSwitcherActive) {
                    return;
                }
                currentIndex = (currentIndex + 1) % imageResources.length;
                updateSmallScreenContent();
                if (handler != null && isImageSwitcherActive) {
                    handler.postDelayed(this, 2000);
                }
            }
        };

        updateSmallScreenContent();
        handler.postDelayed(runnable, 2000);
    }

    private void updateSmallScreenContent() {
        if (smallScreenBinding != null) {
            smallScreenBinding.guideImageView.setImageResource(imageResources[currentIndex]);
            smallScreenBinding.txtWaitInsertTapCard.setText(Html.fromHtml(textResources[currentIndex], Html.FROM_HTML_MODE_COMPACT));
        }
    }

    /**
     * Dynamically set Lottie animations according to the device model
     */
    private void setupCommonAnimation() {
        String deviceModel = DeviceUtils.getPhoneModel();
        TRACE.d("model:" + deviceModel);
        if (defaultBinding != null) {
            String deviceType = SPUtils.getInstance().getString("device_type", "");
            
            if ("BLUETOOTH".equals(deviceType) || "USB".equals(deviceType) || "BLUETOOTH_BLE".equals(deviceType)) {
                defaultBinding.animationView.setAnimation("QPosCute_checkCard.json");
                defaultBinding.animationView.setImageAssetsFolder("QPosCute_images/");
            } else if (DeviceModelUtils.isD20()) {
                defaultBinding.animationView.setAnimation("D20_checkCardImg.json");
                defaultBinding.animationView.setImageAssetsFolder("D20_images/");
            } else if (DeviceModelUtils.isD80()) {
                defaultBinding.animationView.setAnimation("D80_checkCard.json");
                defaultBinding.animationView.setImageAssetsFolder("D80_images/");
            } else if (DeviceModelUtils.isD80K()) {
                defaultBinding.animationView.setAnimation("D80_checkCard.json");
                defaultBinding.animationView.setImageAssetsFolder("D80K_images/");
            } else if (DeviceModelUtils.isD60()) {
                defaultBinding.animationView.setAnimation("D60_checkCard.json");
                defaultBinding.animationView.setImageAssetsFolder("D60_images/");
            } else {//D30
                defaultBinding.animationView.setAnimation("D30_checkCard.json");
                defaultBinding.animationView.setImageAssetsFolder("D30_images/");
            }
            defaultBinding.animationView.loop(true);
            defaultBinding.animationView.playAnimation();
        }
    }

    private void initConnectionCallback() {
        connectionCallback = new ConnectionServiceCallback() {
            @Override
            public void onRequestNoQposDetected() {
                ToastUtils.showLong("Device connected fail");
            }

            @Override
            public void onRequestQposConnected() {
                ToastUtils.showLong("Device connected");
                updateDeviceInfoUI();
            }

            @Override
            public void onRequestQposDisconnected() {
                ToastUtils.showLong("Device disconnected");
                finish();
            }
        };
    }

    private void updateDeviceInfoUI() {
        String firmwareVersion = SPUtils.getInstance().getString("firmwareVersion");
        String posID = SPUtils.getInstance().getString("posID");
        String deviceInfo = "POSINFO: " + firmwareVersion + " SN: " + posID;
        if (DeviceUtils.getScreenSize(this) <= 3.0) {
            smallScreenBinding = DataBindingUtil.setContentView(this, R.layout.activity_payment_small_screen);
            smallScreenBinding.setViewModel(viewModel);
            smallScreenBinding.txtDeviceInfo.setText(deviceInfo);
            initSmallScreenUI();
        } else if (DeviceUtils.isFrontNFCDevices()) {
            TRACE.i("is FrontNFCDevices");
            frontNfcBinding = DataBindingUtil.setContentView(this, R.layout.activity_payment_front_nfc);
            frontNfcBinding.setViewModel(viewModel);
            frontNfcBinding.txtDeviceInfo.setText(deviceInfo);
            initFrontNFCUI();
        } else {
            TRACE.i("is d20");
            defaultBinding = DataBindingUtil.setContentView(this, R.layout.activity_payment_default);
            defaultBinding.setViewModel(viewModel);
            defaultBinding.txtDeviceInfo.setText("POSINFO: " + firmwareVersion + "\nSN: " + posID);
            initCommonUI();
        }
    }

    private android.widget.EditText getPinpadEditText() {
        if (DeviceUtils.getScreenSize(this) <= 3.0) {
            return smallScreenBinding != null ? smallScreenBinding.pinpadEditText : null;
        } else if (DeviceUtils.isFrontNFCDevices()) {
            return frontNfcBinding != null ? frontNfcBinding.pinpadEditText : null;
        } else {
            return defaultBinding != null ? defaultBinding.pinpadEditText : null;
        }
    }

    /**
     * Start payment transaction in background thread
     * Handles device connection and transaction initialization
     */
    private void startTransaction() {
        new Thread(() -> {
            if (!POSManager.getInstance().isDeviceConnected()) {
                POSManager.getInstance().connect(deviceAddress, connectionCallback);
            } else {
                // if device has connected, just register connection callback
                POSManager.getInstance().registerConnectionCallback(connectionCallback);
            }
            TRACE.i("start Transaction now===");

            POSManager.getInstance().startTransaction(amount, paymentServiceCallback);
        }).start();
    }

    /**
     * Inner class to handle payment callbacks
     * Implements all payment related events and UI updates
     */
    private class PaymentCallback implements PaymentServiceCallback {

        @Override
        public void onRequestTime() {
            terminalTime = new SimpleDateFormat("yyyyMMddHHmmss").format(Calendar.getInstance().getTime());
            TRACE.d("onRequestTime: " + terminalTime);
            POSManager.getInstance().sendTime(terminalTime);
        }

        @Override
        public void onRequestSelectEmvApp(ArrayList<String> appList) {
            TRACE.d("onRequestSelectEmvApp():" + appList.toString());
            Dialog dialog = new Dialog(PaymentActivity.this);
            dialog.setContentView(R.layout.emv_app_dialog);
            dialog.setTitle(R.string.please_select_app);
            String[] appNameList = new String[appList.size()];
            for (int i = 0; i < appNameList.length; ++i) {
                appNameList[i] = appList.get(i);
            }
            ListView appListView = dialog.findViewById(R.id.appList);
            appListView.setAdapter(new ArrayAdapter<>(PaymentActivity.this, android.R.layout.simple_list_item_1, appNameList));
            appListView.setOnItemClickListener((parent, view, position, id) -> {
                POSManager.getInstance().selectEmvApp(position);
                TRACE.d("select emv app position = " + position);
                dialog.dismiss();
            });
            dialog.findViewById(R.id.cancelButton).setOnClickListener(v -> {
                POSManager.getInstance().cancelSelectEmvApp();
                dialog.dismiss();
            });
            dialog.show();
        }

        /**
         * Handle PIN input request
         * Sets up PIN pad and keyboard for user input
         *
         * @param dataList    List of PIN data
         * @param offlineTime Offline PIN try count
         */
        @Override
        public void onQposRequestPinResult(List<String> dataList, int offlineTime) {
            TRACE.d("onQposRequestPinResult = " + dataList + "\nofflineTime: " + offlineTime);
            //When users call api pos.setPinPadType(QPOSService.PinPadType.INTERNAL) before doTrade,
            // the sdk won't call here and show a internal keyboard instead.
            viewModel.stopLoading();
            viewModel.clearErrorState();
//            viewModel.showPinpad.set(true);
            if (keyboardUtil != null) {
                keyboardUtil.hide();
            }
            keyboardUtil = new KeyboardUtil(PaymentActivity.this, getRootLayout(), dataList);
            keyboardUtil.initKeyboard(MyKeyboardView.KEYBOARDTYPE_Only_Num_Pwd, value -> {
                POSManager.getInstance().pinMapSync(value, 60);
            }, getPinpadEditText());//Random keyboard with listener
        }

        @Override
        public void onRequestSetPin() {//CR100 devices
            TRACE.i("onRequestSetPin()");
            isPinBack = true;
            // Clear previous error state when entering PIN input
            viewModel.clearErrorState();
            viewModel.titleText.set(getString(R.string.input_pin));
            pinPadDialog = new PinPadDialog(PaymentActivity.this);
            pinPadDialog.getPayViewPass().setRandomNumber(true).setPayClickListener(POSManager.getInstance().getQPOSService(), new PinPadView.OnPayClickListener() {
                @Override
                public void onCencel() {
                    POSManager.getInstance().cancelPin();
                    pinPadDialog.dismiss();
                }

                @Override
                public void onPaypass() {
                    POSManager.getInstance().bypassPin();
                    pinPadDialog.dismiss();
                }

                @Override
                public void onConfirm(String password) {
                    String pinBlock = QPOSUtil.buildISO4PinBlock(POSManager.getInstance().getIsoFormat4PinBlockParams(), password);// build the ISO format4 pin block
                    if (pinBlock != null && !pinBlock.isEmpty()) {
                        POSManager.getInstance().sendCvmPin(pinBlock.getBytes(), true);
                    } else {
                        POSManager.getInstance().cancelTransaction();
                    }
                    pinPadDialog.dismiss();
                }
            });

        }

        @Override
        public void onRequestDisplay(QPOSService.Display displayMsg) {
            if(DeviceModelUtils.isD80()){
                ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(PaymentActivity.this);
                if(viceScreenManager.getPowerOnStatus() == 1){
                    String displayMsgStr = HandleTxnsResultUtils.getDisplayMessage(displayMsg, PaymentActivity.this);
                    // 创建副屏"执行中"视图:加载动画 + 金额 + 提示文本
                    ProcessingDisplayView view = new ProcessingDisplayView(PaymentActivity.this);
                    view.setAmount("$" + DeviceUtils.convertAmountToCents(amount));
                    view.setMessage(displayMsgStr);
                    viceScreenManager.show(view);
                }
            }
            TRACE.d("onRequestDisplay(Display displayMsg):" + displayMsg.toString());
            String msg = "";
            if (displayMsg == QPOSService.Display.MSR_DATA_READY) {
                android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(PaymentActivity.this);
                builder.setTitle("Audio");
                builder.setMessage("Success,Contine ready");
                builder.setPositiveButton("Confirm", null);
                builder.show();
            } else if (displayMsg == QPOSService.Display.INPUT_ONLINE_PIN || displayMsg == QPOSService.Display.INPUT_OFFLINE_PIN) {
                TRACE.d("onRequestDisplay(Display displayMsg):pin input" + displayMsg.toString());
                viewModel.stopLoading();
                viewModel.clearErrorState();
                pauseAnimation();
            } else {
                msg = HandleTxnsResultUtils.getDisplayMessage(displayMsg, PaymentActivity.this);
                if (handler != null && runnable != null) {
                    handler.removeCallbacks(runnable);
                }
                pauseAnimation();
                viewModel.startLoading(msg);
            }
        }

        @Override
        public void onDoTradeResult(QPOSService.DoTradeResult result, Hashtable<String, String> decodeData) {
            TRACE.i("onDoTradeResult = " + result);
            if (decodeData != null) {
                TRACE.i("decodeData = " + decodeData);
            }
            PaymentResult paymentResult = new PaymentResult();
            if (result == QPOSService.DoTradeResult.ICC) {
                viewModel.cardInsertedState();
                POSManager.getInstance().doEmvAPP();
            } else if (result == QPOSService.DoTradeResult.NFC_ONLINE || result == QPOSService.DoTradeResult.NFC_OFFLINE) {
                handleNFCTransaction(decodeData, paymentResult);
            } else if (result == QPOSService.DoTradeResult.MCR) {
                handleMCRTransaction(decodeData, paymentResult);
            } else if (result == QPOSService.DoTradeResult.PLS_SEE_PHONE) {
                viewModel.showPinpad.set(false);
                if (keyboardUtil != null) {
                    keyboardUtil.hide();
                }
                viewModel.startLoading(getString(R.string.pls_see_phone));
            } else {//NFC DECLINED
                handleNFCCDeclined();
            }
        }

        @Override
        public void onTransactionResult(PaymentResult result) {
            viewModel.startLoading("processing");
            if (result.getStatus() != null && result.getStatus().equals(QPOSService.TransactionResult.APPROVED.name())) {
                pauseAnimation();
                result.setAmount(amount);
                if (result.getTlv() != null) {
                    String content = getString(R.string.batch_data);
                    content += result.getTlv();
                    PaymentModel paymentModel = viewModel.setTransactionSuccess(content);
                    List<TLV> list = TLVParser.parse(result.getTlv());
                    TLV tlvMaskedPan = TLVParser.searchTLV(list, "C4");
                    paymentStatus(amount, tlvMaskedPan == null ? paymentModel.getCardNo() : tlvMaskedPan.value, terminalTime, "");
                }
            } else {
                viewModel.showPinpad.set(false);
                if (keyboardUtil != null) {
                    keyboardUtil.hide();
                }
                if (result.getStatus() != null && result.getStatus().equals(QPOSService.Error.BAD_SWIPE.name())) {
                    viewModel.startLoading("Bad swipe, pls try again");
                    return;
                }

                if (result.getStatus() != null && !result.getStatus().isEmpty()) {
                    paymentStatus("", "", "", result.getStatus());
                    viewModel.setTransactionFailed(result.getStatus());
                }
            }
        }

        /**
         * Handle online process request
         * Sends transaction data to server for online authorization
         *
         * @param tlv TLV format transaction data
         */
        @Override
        public void onRequestOnlineProcess(final String tlv) {
            TRACE.d("onRequestOnlineProcess" + tlv);
            viewModel.showPinpad.set(false);
            viewModel.startLoading(getString(R.string.online_process_requested));

            Hashtable<String, String> decodeData = POSManager.getInstance().anlysEmvIccData(tlv);
            TRACE.i("decodeData" + decodeData);
            PaymentModel paymentModel = new PaymentModel();
            paymentModel.setAmount(amount);

            String cardNo = extractCardNo(decodeData, tlv);
            String cardOrg = AdvancedBinDetector.detectCardType(cardNo).getDisplayName();

            paymentModel.setCardNo(cardNo);
            paymentModel.setCardOrg(cardOrg);
            viewModel.saveTransactionTime(terminalTime);
            viewModel.requestOnlineAuth(true, paymentModel);
        }

        @Override
        public void onReturnGetPinInputResult(int num, QPOSService.PinError error, int minLen, int maxLen) {
            TRACE.i("onReturnGetPinInputResult  ===" + num);
            android.widget.EditText pinpadEditText = getPinpadEditText();
            if (pinpadEditText == null) return;

            if (num == -1) {
                isPinBack = false;
                pinpadEditText.setText("");
                viewModel.onPinInputCompleted();
                if (keyboardUtil != null) {
                    keyboardUtil.hide();
                }
            } else {
                StringBuilder s = new StringBuilder();
                for (int i = 0; i < num; i++) {
                    s.append("*");
                }
                pinpadEditText.setText(s.toString());
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (!isPinBack) {
            new Thread(() -> {
                POSManager.getInstance().cancelTransaction();
                runOnUiThread(this::finish);
            }).start();
        }
    }

    @Override
    protected void onDestroy() {
        PaymentFlowState.onScreenStopped();
        super.onDestroy();
        LogFileConfig.getInstance(this).readLog();
        POSManager.getInstance().unregisterCallbacks();
        cleanupHandler();
        if (keyboardUtil != null) {
            keyboardUtil.hide();
            keyboardUtil = null;
        }
    }

    private void cleanupHandler() {
        isImageSwitcherActive = false;
        if (handler != null && runnable != null) {
            handler.removeCallbacks(runnable);
            handler = null;
            runnable = null;
        }
    }

    private String extractCardNo(Hashtable<String, String> decodeData, String tlv) {
        if ("32".equals(decodeData.get("formatID")) || "70".equals(decodeData.get("formatID"))) {
            return decodeData.get("maskedPAN") != null ? decodeData.get("maskedPAN") : "";
        } else {
            List<TLV> tlvList = TLVParser.parse(tlv);
            TLV cardNoTlv = TLVParser.searchTLV(tlvList, "C4");
            if (cardNoTlv == null || cardNoTlv.value == null) {
                return "";
            }
            String cardNo = cardNoTlv.value;
            if (cardNo.endsWith("f")) {
                cardNo = cardNo.substring(0, cardNo.length() - 1);
            }
            return cardNo;
        }
    }

    private void handleNFCTransaction(Hashtable<String, String> decodeData, PaymentResult paymentResult) {
        Hashtable<String, String> batchData = POSManager.getInstance().getNFCBatchData();
        String tlv = batchData.get("tlv");
        TRACE.i("NFC Batch data: " + tlv);

        paymentResult.setAmount(amount);
        viewModel.saveTransactionTime(terminalTime);
        paymentResult.setMaskedPAN(decodeData != null && decodeData.get("maskedPAN") != null ? decodeData.get("maskedPAN") : "");
        maskedPAN = paymentResult.getMaskedPAN();
        HandleTxnsResultUtils.handleDoTradeResult(paymentResult, decodeData, viewModel);
        pauseAnimation();
    }

    private void handleMCRTransaction(Hashtable<String, String> decodeData, PaymentResult paymentResult) {
        paymentResult.setAmount(amount);
        viewModel.saveTransactionTime(terminalTime);
        paymentResult.setMaskedPAN(decodeData != null && decodeData.get("maskedPAN") != null ? decodeData.get("maskedPAN") : "");
        maskedPAN = paymentResult.getMaskedPAN();
        HandleTxnsResultUtils.handleDoTradeResult(paymentResult, decodeData, viewModel);
        pauseAnimation();
    }

    private void handleNFCCDeclined() {
        viewModel.showPinpad.set(false);
        if (keyboardUtil != null) {
            keyboardUtil.hide();
        }
        String errorMsg = "NFC Declined";
        paymentStatus("", "", "", errorMsg);
        viewModel.setTransactionFailed(errorMsg);
    }

    private void paymentStatus(String amount, String maskedPAN, String terminalTime, String errorMsg) {
        TRACE.d("paymentStatus maskedPAN:" + maskedPAN);
        if (isStarting.compareAndSet(false, true)) {
            Handler mainHandler = new Handler(Looper.getMainLooper());
            try {
                Intent intent = new Intent(PaymentActivity.this, PaymentStatusActivity.class);
                if (amount != null && !amount.isEmpty()) {
                    intent.putExtra("amount", amount);
                    intent.putExtra("maskedPAN", maskedPAN);
                    intent.putExtra("terminalTime", terminalTime);
                } else if (errorMsg != null && !errorMsg.isEmpty()) {
                    intent.putExtra("errorMsg", errorMsg);
                }
                getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                startActivity(intent);
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);

                mainHandler.postDelayed(() -> {
                    if (!isFinishing()) {
                        finish();
                        overridePendingTransition(0, 0);
                    }
                }, 400);
            } finally {
                mainHandler.postDelayed(() -> isStarting.set(false), 500);
            }
        }
    }

    private com.airbnb.lottie.LottieAnimationView getAnimationView() {
        if (DeviceUtils.isFrontNFCDevices()) {
            return frontNfcBinding != null ? frontNfcBinding.animationView : null;
        } else {
            return defaultBinding != null ? defaultBinding.animationView : null;
        }
    }

    private View getRootLayout() {
        if (DeviceUtils.isFrontNFCDevices()) {
            return frontNfcBinding != null ? frontNfcBinding.getRoot() : null;
        } else if (DeviceUtils.getScreenSize(this) <= 3.0) {
            return smallScreenBinding != null ? smallScreenBinding.getRoot() : null;
        } else {
            return defaultBinding != null ? defaultBinding.getRoot() : null;
        }
    }

    // pause animation
    private void pauseAnimation() {
        com.airbnb.lottie.LottieAnimationView animationView = getAnimationView();
        if (animationView != null) {
            animationView.pauseAnimation();
        }
    }

}