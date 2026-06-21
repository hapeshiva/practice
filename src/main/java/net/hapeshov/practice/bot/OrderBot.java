package net.hapeshov.practice.bot;

import net.hapeshov.practice.model.Order;
import net.hapeshov.practice.model.OrderStatus;
import net.hapeshov.practice.model.Product;
import net.hapeshov.practice.repository.OrderRepository;
import net.hapeshov.practice.repository.ProductRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class OrderBot extends TelegramLongPollingBot {

    private final String botUsername;
    private final String botToken;

    @Value("${telegram.bot.manager-chat-id}")
    private String managerChatId;

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;

    private final ConcurrentHashMap<Long, String> userState = new ConcurrentHashMap<>();
    private static final String STATE_AWAITING_QUANTITY = "AWAITING_QUANTITY_";
    private static final String STATE_AWAITING_SUGGESTION = "AWAITING_SUGGESTION";
    private static final String STATE_AWAITING_CANCELLATION_REASON = "AWAITING_CANCELLATION_REASON_";
    private static final String STATE_AWAITING_EDIT = "AWAITING_EDIT_";

    public OrderBot(@Value("${telegram.bot.token}") String botToken,
                    @Value("${telegram.bot.name}") String botUsername,
                    OrderRepository orderRepository,
                    ProductRepository productRepository) {
        super(botToken);
        this.botToken = botToken;
        this.botUsername = botUsername;
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
    }

    @Bean
    public CommandLineRunner run(TelegramBotsApi telegramBotsApi) {
        return args -> {
            telegramBotsApi.registerBot(this);
        };
    }

    @Bean
    public TelegramBotsApi telegramBotsApi() throws TelegramApiException {
        return new TelegramBotsApi(DefaultBotSession.class);
    }

    @Override
    public String getBotUsername() {
        return botUsername;
    }

    @Override
    public String getBotToken() {
        return botToken;
    }

    @Override
    public void onUpdateReceived(Update update) {
        if (update.hasCallbackQuery()) {
            handleCallbackQuery(update);
        } else if (update.hasMessage() && update.getMessage().hasText()) {
            handleTextMessage(update);
        }
    }

    private void handleTextMessage(Update update) {
        long chatId = update.getMessage().getChatId();
        String text = update.getMessage().getText();
        String state = userState.get(chatId);

        if (state != null) {
            if (state.startsWith(STATE_AWAITING_QUANTITY)) {
                long productId = Long.parseLong(state.substring(STATE_AWAITING_QUANTITY.length()));
                try {
                    int quantity = Integer.parseInt(text);
                    if (quantity > 0) {
                        createOrder(productId, quantity, update.getMessage().getFrom());
                        userState.remove(chatId);
                    } else {
                        sendMessage(chatId, "Количество должно быть положительным числом.");
                    }
                } catch (NumberFormatException e) {
                    sendMessage(chatId, "Пожалуйста, введите корректное число.");
                }
            } else if (state.equals(STATE_AWAITING_SUGGESTION)) {
                createSuggestionOrder(text, update.getMessage().getFrom());
                userState.remove(chatId);
            } else if (state.startsWith(STATE_AWAITING_CANCELLATION_REASON)) {
                long orderId = Long.parseLong(state.substring(STATE_AWAITING_CANCELLATION_REASON.length()));
                cancelOrder(orderId, text);
                userState.remove(chatId);
            } else if (state.startsWith(STATE_AWAITING_EDIT)) {
                long orderId = Long.parseLong(state.substring(STATE_AWAITING_EDIT.length()));
                editOrder(orderId, text);
                userState.remove(chatId);
            }
        } else if ("/start".equals(text)) {
            sendWelcomeMessage(chatId);
        }
    }

    private void handleCallbackQuery(Update update) {
        String callbackData = update.getCallbackQuery().getData();
        long chatId = update.getCallbackQuery().getMessage().getChatId();
        int messageId = update.getCallbackQuery().getMessage().getMessageId();

        if ("select_product".equals(callbackData)) {
            showProductList(chatId, messageId);
        } else if ("suggest_own".equals(callbackData)) {
            requestSuggestion(chatId);
            userState.put(chatId, STATE_AWAITING_SUGGESTION);
        } else if (callbackData.startsWith("product_")) {
            long productId = Long.parseLong(callbackData.substring("product_".length()));
            requestQuantity(chatId, productId);
            userState.put(chatId, STATE_AWAITING_QUANTITY + productId);
        } else if (callbackData.startsWith("confirm_")) {
            long orderId = Long.parseLong(callbackData.substring("confirm_".length()));
            confirmOrder(orderId, messageId);
        } else if (callbackData.startsWith("cancel_")) {
            long orderId = Long.parseLong(callbackData.substring("cancel_".length()));
            requestCancellationReason(chatId, orderId);
        } else if (callbackData.startsWith("edit_")) {
            long orderId = Long.parseLong(callbackData.substring("edit_".length()));
            requestEdit(chatId, orderId);
        }
    }

    private void sendWelcomeMessage(long chatId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Здравствуйте! Вы можете выбрать готовый товар или предложить свой вариант.");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(
                createButton("🛍️ Выбрать товар", "select_product"),
                createButton("💡 Предложить свой вариант", "suggest_own")
        ));
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);
        sendMessage(message);
    }

    private void showProductList(long chatId, int messageId) {
        List<Product> products = productRepository.findAll();
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (Product product : products) {
            rows.add(List.of(createButton(
                    product.getName() + " - " + product.getPrice() + " руб.",
                    "product_" + product.getId()
            )));
        }
        markup.setKeyboard(rows);
        
        EditMessageText editMessage = new EditMessageText();
        editMessage.setChatId(String.valueOf(chatId));
        editMessage.setMessageId(messageId);
        editMessage.setText("Выберите товар из списка:");
        editMessage.setReplyMarkup(markup);
        editMessage(editMessage);
    }
    
    private void requestQuantity(long chatId, long productId) {
        sendMessage(chatId, "Введите желаемое количество:");
    }

    private void requestSuggestion(long chatId) {
        sendMessage(chatId, "Опишите ваш заказ или предложение в одном сообщении.");
    }

    private void createOrder(long productId, int quantity, org.telegram.telegrambots.meta.api.objects.User user) {
        productRepository.findById(productId).ifPresent(product -> {
            Order order = new Order();
            order.setCustomerChatId(user.getId());
            order.setCustomerName(user.getFirstName());
            order.setProduct(product);
            order.setQuantity(quantity);
            order.setStatus(OrderStatus.NEW);
            order.setOrderDetails(product.getName());
            orderRepository.save(order);

            sendMessage(user.getId(), String.format("Ваш заказ на '%s' (%d шт.) принят и ожидает подтверждения.", product.getName(), quantity));
            sendOrderToManager(order);
        });
    }

    private void createSuggestionOrder(String suggestion, org.telegram.telegrambots.meta.api.objects.User user) {
        Order order = new Order();
        order.setCustomerChatId(user.getId());
        order.setCustomerName(user.getFirstName());
        order.setProduct(null); // No product, it's a suggestion
        order.setQuantity(1); // Default quantity
        order.setStatus(OrderStatus.NEW);
        order.setOrderDetails(suggestion);
        orderRepository.save(order);

        sendMessage(user.getId(), "Ваше предложение принято и отправлено на рассмотрение.");
        sendOrderToManager(order);
    }

    private void sendOrderToManager(Order order) {
        String messageText;
        if (order.getProduct() != null) {
            messageText = String.format(
                    "Новый заказ #%d\nОт: %s\nТовар: %s\nКоличество: %d шт.\nЦена за шт.: %.2f руб.",
                    order.getId(), order.getCustomerName(), order.getProduct().getName(), order.getQuantity(), order.getProduct().getPrice()
            );
        } else {
            messageText = String.format(
                    "Новое предложение #%d\nОт: %s\nТекст: %s",
                    order.getId(), order.getCustomerName(), order.getOrderDetails()
            );
        }

        SendMessage message = new SendMessage(managerChatId, messageText);
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(
                createButton("✅ Подтвердить", "confirm_" + order.getId()),
                createButton("❌ Отменить", "cancel_" + order.getId()),
                createButton("✏️ Редактировать", "edit_" + order.getId())
        ));
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);
        sendMessage(message);
    }

    private void confirmOrder(long orderId, int messageId) {
        orderRepository.findById(orderId).ifPresent(order -> {
            order.setStatus(OrderStatus.CONFIRMED);
            orderRepository.save(order);

            sendMessage(order.getCustomerChatId(), "✅ Ваш заказ #" + order.getId() + " на '" + order.getOrderDetails() + "' подтвержден!");

            String newText = "Заказ #" + orderId + " ✅ ПОДТВЕРЖДЕН";
            editMessage(Long.parseLong(managerChatId), messageId, newText, null);
        });
    }

    private void requestCancellationReason(long chatId, long orderId) {
        userState.put(chatId, STATE_AWAITING_CANCELLATION_REASON + orderId);
        sendMessage(chatId, "Введите причину отмены для заказа #" + orderId);
    }

    private void cancelOrder(long orderId, String reason) {
        orderRepository.findById(orderId).ifPresent(order -> {
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationReason(reason);
            orderRepository.save(order);

            sendMessage(order.getCustomerChatId(), "❌ Ваш заказ #" + order.getId() + " был отменен. Причина: " + reason);
            sendMessage(Long.parseLong(managerChatId), "Заказ #" + orderId + " ❌ ОТМЕНЕН (Причина: " + reason + ")");
        });
    }

    private void requestEdit(long chatId, long orderId) {
        userState.put(chatId, STATE_AWAITING_EDIT + orderId);
        sendMessage(chatId, "Введите новый текст/детали для заказа #" + orderId);
    }

    private void editOrder(long orderId, String newDetails) {
        orderRepository.findById(orderId).ifPresent(order -> {
            order.setOrderDetails(newDetails);
            orderRepository.save(order);

            sendMessage(order.getCustomerChatId(), "✏️ Ваш заказ #" + order.getId() + " был изменен. Новые детали: " + newDetails);
            sendMessage(Long.parseLong(managerChatId), "Заказ #" + orderId + " ✏️ ИЗМЕНЕН. Новые детали: " + newDetails);
        });
    }

    private InlineKeyboardButton createButton(String text, String callbackData) {
        InlineKeyboardButton button = new InlineKeyboardButton();
        button.setText(text);
        button.setCallbackData(callbackData);
        return button;
    }

    private void sendMessage(long chatId, String text) {
        sendMessage(new SendMessage(String.valueOf(chatId), text));
    }

    private void sendMessage(SendMessage message) {
        try {
            execute(message);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

    private void editMessage(long chatId, int messageId, String text, InlineKeyboardMarkup markup) {
        EditMessageText message = new EditMessageText();
        message.setChatId(String.valueOf(chatId));
        message.setMessageId(messageId);
        message.setText(text);
        message.setReplyMarkup(markup);
        editMessage(message);
    }
    
    private void editMessage(EditMessageText message) {
        try {
            execute(message);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }
}
