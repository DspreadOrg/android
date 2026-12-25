package com.dspread.pos.ui.home;

import android.app.Application;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.databinding.ObservableField;

import com.dspread.pos.common.base.BaseAppViewModel;
import com.dspread.pos.dualScreen.manager.ViceScreenManager;
import com.dspread.pos.dualScreen.view.AmountDisplayView;
import com.dspread.pos.utils.DeviceModelUtils;
import com.dspread.pos.utils.TRACE;
import com.dspread.pos_android_app.R;

import me.goldze.mvvmhabit.binding.command.BindingCommand;
import me.goldze.mvvmhabit.bus.event.SingleLiveEvent;
import me.goldze.mvvmhabit.utils.SPUtils;
import me.goldze.mvvmhabit.utils.ToastUtils;

public class HomeViewModel extends BaseAppViewModel {
    public ObservableField<String> amount = new ObservableField<>("¥0.00");
    public SingleLiveEvent<Long> paymentStartEvent = new SingleLiveEvent<>();
    public ObservableField<Boolean> amountValid = new ObservableField<>(false);
    public ObservableField<Boolean> isD70 = new ObservableField<>(false);

    public StringBuilder amountBuilder = new StringBuilder();
    private static final int MAX_DIGITS = 12; // Maximum amount digits
    
    public HomeViewModel(@NonNull Application application) {
        super(application);
        if("D70".equals(Build.MODEL)){
            isD70.set(true);
        }else {
            isD70.set(false);
        }
    }
    
    // Update amount display
    private void updateAmountDisplay() {
        if (amountBuilder.length() == 0) {
            amount.set("$0.00");
            amountValid.set(false);
            if(DeviceModelUtils.isD80()) {
                ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(getApplication());
                if(viceScreenManager.getPowerOnStatus() == 1){
                    AmountDisplayView view = new AmountDisplayView(getApplication());
                    view.setAmount(amount.get());
                    viceScreenManager.show(view);
                }
            }
            return;
        }
        amountValid.set(true);
        String amountStr = amountBuilder.toString();
        // Convert to display an amount with two decimal places
        if (amountStr.length() == 1) {
            amount.set(String.format("$0.0%s", amountStr));
        } else if (amountStr.length() == 2) {
            amount.set(String.format("$0.%s", amountStr));
        } else {
            String intPart = amountStr.substring(0, amountStr.length() - 2);
            String decimalPart = amountStr.substring(amountStr.length() - 2);
            amount.set(String.format("$%s.%s", intPart, decimalPart));
        }
        TRACE.i("HomeviewModel amount:" + amountBuilder.toString());
        if(DeviceModelUtils.isD80()) {
            ViceScreenManager viceScreenManager = ViceScreenManager.getInstance(getApplication());
            if(viceScreenManager.getPowerOnStatus() == 1){
                AmountDisplayView view = new AmountDisplayView(getApplication());
                view.setAmount(amount.get());
                viceScreenManager.show(view);
            }
        }

    }

    public void clearAmount() {
        amountBuilder.setLength(0);
        amount.set("$0.00");
        amountValid.set(false);
    }

    public void onNumberClick(String number){
        if (amountBuilder.length() >= MAX_DIGITS) {
            return;
        }

        if (amountBuilder.length() == 0 && (number.equals("0") || number.equals("00"))) {
            return;
        }

        amountBuilder.append(number);
        updateAmountDisplay();
    }

    public void onClearClickCommand(){
        TRACE.i("delete the amount");
        if(amountBuilder.length() > 0){
            amountBuilder.delete(amountBuilder.length() - 1, amountBuilder.length());
        }
        updateAmountDisplay();
    }

    // Confirm button command
    public BindingCommand onConfirmClickCommand = new BindingCommand(() -> {
        if(amountBuilder.length() == 0){
            if(SPUtils.getInstance().getString("transactionType") != null && !"".equals(SPUtils.getInstance().getString("transactionType"))){
                String transactionTypeString = SPUtils.getInstance().getString("transactionType");
                if(transactionTypeString.equals("CHANGE_PIN") || transactionTypeString.equals("BALANCE") ||transactionTypeString.equals("BALANCE_UPDATE") ||transactionTypeString.equals("INQUIRY")){
                    paymentStartEvent.postValue(0l);
                }else {
                    ToastUtils.showShort(R.string.set_amount);
                }
            }else {
                ToastUtils.showShort(R.string.set_amount);
            }
        }else {
            try {
                long amountInCents = Long.parseLong(amountBuilder.toString());
                paymentStartEvent.postValue(amountInCents);
            } catch (NumberFormatException e) {
                ToastUtils.showShort(R.string.set_amount);
            }
        }
    });

    /**
     * True while the pending payment was started by an external serial amount:
     * the payment method page then auto-confirms the Card payment method.
     * Consumed by HomeFragment right after the payment start event is delivered.
     */
    public boolean autoCardPayment = false;

    /**
     * Applies an amount received from an external device (CDC serial) and
     * automatically triggers the next button to start the payment flow.
     *
     * @param amountCents amount in cents, must be greater than 0
     */
    public void applyExternalAmount(long amountCents) {
        if (amountCents <= 0 || String.valueOf(amountCents).length() > MAX_DIGITS) {
            TRACE.w("applyExternalAmount rejected: " + amountCents);
            return;
        }
        amountBuilder.setLength(0);
        amountBuilder.append(amountCents);
        updateAmountDisplay();
        autoCardPayment = true;
        onConfirmClickCommand.execute();
    }
}