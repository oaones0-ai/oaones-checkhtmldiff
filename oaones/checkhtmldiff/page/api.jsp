<%@ page language="java" pageEncoding="UTF-8" contentType="application/json; charset=UTF-8" trimDirectiveWhitespaces="true" %>
<%@ page import="com.customization.oaones.checkhtmldiff.CompareEndpoint,weaver.hrm.HrmUserVarify" %>
<%
    request.setCharacterEncoding("UTF-8");
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("X-Content-Type-Options", "nosniff");
    out.print(CompareEndpoint.handle(request, response, HrmUserVarify.getUser(request, response)));
%>
