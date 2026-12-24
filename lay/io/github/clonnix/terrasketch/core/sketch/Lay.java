package io.github.clonnix.terrasketch.core.sketch;
import java.util.*;
public class Lay { static double S; static Stroke.Point p(double x,double z,int h){return new Stroke.Point(x*S,z*S,h,Strictness.CLOSE);}
 static Stroke m(Stroke.Point... p){return new Stroke(StrokeKind.MOUNTAINS,StrokeKind.MOUNTAINS.standard(),List.of(p));}
 public static void main(String[] a){S=Double.parseDouble(a[0]);int h=Integer.parseInt(a[1]);var k=new Sketch(List.of(m(p(111,250,h),p(169,208,h),p(174,243,h)),m(p(375,399,h),p(312,453,h)),m(p(284,71,h)),m(p(348,249,h)),m(p(247,435,h)),
  new Stroke(StrokeKind.RIVER,StrokeKind.RIVER.standard(),List.of(p(120,421,56),p(243,341,56),p(444,331,56),p(507,299,56)))));
  var l=new RoughLook(k,63).layout();
  System.out.println(Arrays.toString(l.grid()).replaceAll("[\\[\\],]","")); System.out.println(Arrays.toString(l.wholes()).replaceAll("[\\[\\],]",""));System.out.println(Arrays.toString(l.parts()).replaceAll("[\\[\\],]","")); } }
